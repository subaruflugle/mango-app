// Mango accounts server: users, their saved progress, and Pro (no ads) subscriptions granted by the admin.
// Everything lives in one Durable Object, so there is nothing to create by hand in Cloudflare.

import { DurableObject } from "cloudflare:workers";

const DAY = 24 * 60 * 60 * 1000;
const TOKEN_TTL = 365 * DAY;
const PLANS = { monthly: 30, yearly: 365 };
const CHUNK = 100 * 1024;
const MAX_PROGRESS = 8 * 1024 * 1024;
const ADMIN = "admin";

export default {
	async fetch(request, env) {
		const url = new URL(request.url);
		if (!url.pathname.startsWith("/api/")) {
			return new Response("Mango", { status: 200 });
		}
		const stub = env.STORE.get(env.STORE.idFromName("main"));
		return stub.fetch(request);
	},
};

export class Store extends DurableObject {
	constructor(ctx, env) {
		super(ctx, env);
		this.env = env;
		this.s = ctx.storage;
	}

	async fetch(request) {
		try {
			return await this.route(request);
		} catch (e) {
			if (e instanceof HttpError) return json({ error: e.message }, e.status);
			return json({ error: "Server error" }, 500);
		}
	}

	async route(request) {
		const { pathname, searchParams } = new URL(request.url);
		const m = request.method;
		if (pathname === "/api/register" && m === "POST") return this.register(await body(request));
		if (pathname === "/api/login" && m === "POST") return this.login(await body(request));
		if (pathname === "/api/badges" && m === "POST") return this.badges(await body(request));
		const session = await this.session(request);
		if (pathname === "/api/me" && m === "GET") return json({ user: await this.view(session.u) });
		if (pathname === "/api/logout" && m === "POST") {
			await this.s.delete("t:" + session.token);
			return json({ ok: true });
		}
		if (pathname === "/api/badge" && m === "POST") return this.claimBadge(session.u, await body(request));
		if (pathname === "/api/progress" && m === "GET") return this.getProgress(session.u);
		if (pathname === "/api/progress" && m === "PUT") return this.putProgress(session.u, await body(request));
		if (pathname.startsWith("/api/admin/")) {
			if (session.u !== ADMIN) throw new HttpError(403, "Admins only");
			if (pathname === "/api/admin/users" && m === "GET") return this.users(searchParams.get("q") || "");
			if (pathname === "/api/admin/pro" && m === "POST") return this.grant(await body(request));
		}
		throw new HttpError(404, "Not found");
	}

	// --- accounts ---

	async register({ username, password }) {
		const name = checkName(username);
		checkPassword(password);
		const key = name.toLowerCase();
		if (key === ADMIN) throw new HttpError(409, "This username is taken");
		if (await this.s.get("u:" + key)) throw new HttpError(409, "This username is taken");
		const salt = randomHex(16);
		await this.s.put("u:" + key, {
			name,
			salt,
			hash: await hashPassword(password, salt),
			pro: null,
			created: Date.now(),
		});
		return this.issue(key);
	}

	async login({ username, password }) {
		const key = String(username || "").trim().toLowerCase();
		const lockKey = "l:" + key;
		const lock = (await this.s.get(lockKey)) || { n: 0, until: 0 };
		if (lock.until > Date.now()) throw new HttpError(429, "Too many attempts, try again later");
		let ok = false;
		if (key === ADMIN) {
			const secret = this.env.ADMIN_PASSWORD || "";
			ok = secret.length > 0 && safeEqual(String(password || ""), secret);
			if (ok && !(await this.s.get("u:" + ADMIN))) {
				await this.s.put("u:" + ADMIN, { name: ADMIN, salt: "", hash: "", pro: null, created: Date.now() });
			}
		} else {
			const user = await this.s.get("u:" + key);
			ok = !!user && safeEqual(await hashPassword(String(password || ""), user.salt), user.hash);
		}
		if (!ok) {
			lock.n += 1;
			if (lock.n >= 10) {
				lock.n = 0;
				lock.until = Date.now() + 15 * 60 * 1000;
			}
			await this.s.put(lockKey, lock);
			throw new HttpError(401, "Wrong username or password");
		}
		await this.s.delete(lockKey);
		return this.issue(key);
	}

	async issue(key) {
		const token = randomHex(32);
		await this.s.put("t:" + token, { u: key, exp: Date.now() + TOKEN_TTL });
		return json({ token, user: await this.view(key) });
	}

	async session(request) {
		const auth = request.headers.get("Authorization") || "";
		const token = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
		if (!token) throw new HttpError(401, "Sign in first");
		const t = await this.s.get("t:" + token);
		if (!t || t.exp < Date.now()) throw new HttpError(401, "Sign in again");
		if (!(await this.s.get("u:" + t.u))) throw new HttpError(401, "Sign in again");
		return { u: t.u, token };
	}

	async view(key) {
		const user = await this.s.get("u:" + key);
		const until = user?.pro?.until || 0;
		return {
			username: user?.name || key,
			isAdmin: key === ADMIN,
			pro: key === ADMIN || until > Date.now(),
			proPlan: user?.pro?.plan || null,
			proUntil: until || null,
		};
	}

	// --- progress: the app's backup, split into pieces small enough for storage ---

	async getProgress(key) {
		const meta = await this.s.get("p:" + key);
		if (!meta) return json({ data: null, updated: null });
		const keys = Array.from({ length: meta.n }, (_, i) => `p:${key}:${i}`);
		const parts = await this.s.get(keys);
		const data = keys.map((k) => parts.get(k) || "").join("");
		return json({ data, updated: meta.updated });
	}

	async putProgress(key, { data }) {
		if (typeof data !== "string" || data.length === 0) throw new HttpError(400, "Nothing to save");
		if (data.length > MAX_PROGRESS) throw new HttpError(413, "Too large");
		const old = await this.s.get("p:" + key);
		const n = Math.ceil(data.length / CHUNK);
		const entries = {};
		for (let i = 0; i < n; i++) entries[`p:${key}:${i}`] = data.slice(i * CHUNK, (i + 1) * CHUNK);
		const updated = Date.now();
		entries["p:" + key] = { n, updated };
		// put() takes at most 128 keys at once
		const all = Object.entries(entries);
		for (let i = 0; i < all.length; i += 100) await this.s.put(Object.fromEntries(all.slice(i, i + 100)));
		if (old && old.n > n) {
			await this.s.delete(Array.from({ length: old.n - n }, (_, i) => `p:${key}:${n + i}`));
		}
		return json({ ok: true, updated });
	}

	// --- comment colours: the name a user shows under comments, tied to their account ---

	async claimBadge(key, { display }) {
		const name = String(display || "").trim();
		if (!name || name.length > 64) throw new HttpError(400, "Bad name");
		const owner = await this.s.get("b:" + name);
		// The first account to claim a name keeps it; only the admin can take one over.
		if (owner && owner !== key && key !== ADMIN) return json({ ok: false });
		const user = await this.s.get("u:" + key);
		if (user.badge && user.badge !== name && (await this.s.get("b:" + user.badge)) === key) {
			await this.s.delete("b:" + user.badge);
		}
		user.badge = name;
		await this.s.put("u:" + key, user);
		await this.s.put("b:" + name, key);
		return json({ ok: true });
	}

	async badges({ names }) {
		const list = Array.isArray(names) ? [...new Set(names.map((n) => String(n)).filter((n) => n && n.length <= 64))].slice(0, 100) : [];
		const result = {};
		if (list.length === 0) return json({ badges: result });
		const owners = await this.s.get(list.map((n) => "b:" + n));
		const keys = [...new Set([...owners.values()])];
		const users = keys.length ? await this.s.get(keys.map((k) => "u:" + k)) : new Map();
		const now = Date.now();
		for (const n of list) {
			const k = owners.get("b:" + n);
			if (!k) continue;
			const u = users.get("u:" + k);
			if (!u || u.badge !== n) continue;
			if (k === ADMIN) result[n] = "admin";
			else if (u.pro && u.pro.until > now) result[n] = u.pro.plan;
		}
		return json({ badges: result });
	}

	// --- admin ---

	async users(q) {
		const query = q.trim().toLowerCase();
		const list = await this.s.list({ prefix: "u:" + query, limit: 100 });
		const result = [];
		for (const [k] of list) result.push(await this.view(k.slice(2)));
		return json({ users: result });
	}

	async grant({ username, plan }) {
		const key = String(username || "").trim().toLowerCase();
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		if (plan === "none") {
			user.pro = null;
		} else if (PLANS[plan]) {
			const from = Math.max(Date.now(), user.pro?.until || 0);
			user.pro = { plan, until: from + PLANS[plan] * DAY };
		} else {
			throw new HttpError(400, "Unknown plan");
		}
		await this.s.put("u:" + key, user);
		return json({ user: await this.view(key) });
	}
}

class HttpError extends Error {
	constructor(status, message) {
		super(message);
		this.status = status;
	}
}

function json(obj, status = 200) {
	return new Response(JSON.stringify(obj), {
		status,
		headers: { "Content-Type": "application/json; charset=utf-8" },
	});
}

async function body(request) {
	try {
		return await request.json();
	} catch {
		throw new HttpError(400, "Bad request");
	}
}

function checkName(username) {
	const name = String(username || "").trim();
	if (!/^[A-Za-z0-9_.-]{3,32}$/.test(name)) {
		throw new HttpError(400, "Username: 3 to 32 letters, digits, _ . -");
	}
	return name;
}

function checkPassword(password) {
	if (typeof password !== "string" || password.length < 6 || password.length > 128) {
		throw new HttpError(400, "Password: at least 6 characters");
	}
}

function randomHex(bytes) {
	const a = new Uint8Array(bytes);
	crypto.getRandomValues(a);
	return [...a].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function hashPassword(password, salt) {
	const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(password), "PBKDF2", false, ["deriveBits"]);
	const bits = await crypto.subtle.deriveBits(
		{ name: "PBKDF2", hash: "SHA-256", salt: new TextEncoder().encode(salt), iterations: 100000 },
		key,
		256,
	);
	return [...new Uint8Array(bits)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function safeEqual(a, b) {
	if (a.length !== b.length) return false;
	let r = 0;
	for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
	return r === 0;
}
