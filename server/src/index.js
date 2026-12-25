// Mango accounts server: users, their saved progress, and Pro (no ads) subscriptions granted by the admin.
// Everything lives in one Durable Object, so there is nothing to create by hand in Cloudflare.

import { DurableObject } from "cloudflare:workers";

const DAY = 24 * 60 * 60 * 1000;
const TOKEN_TTL = 365 * DAY;
const PLANS = { monthly: 30, yearly: 365 };
const CHUNK = 100 * 1024;
const MAX_PROGRESS = 8 * 1024 * 1024;
const ADMIN = "admin";
// reading history: one record per work, newest first
const HISTORY_MAX = 2000; // records kept per user; the oldest go past this
const HISTORY_BULK = 200; // records accepted in one POST /api/history
const HISTORY_PAGE = 50; // records in one GET /api/history page
const HISTORY_PAGE_MAX = 100;
const TOMBSTONE_DAYS = 90; // how long a deleted record is remembered for other devices
const BACKUP_SLOTS = ["tachibk"]; // saved blobs besides the original "progress" slot

const DISCORD_PUBLIC_KEY = "d78815985f214a6a8499ee808984fadfe0255b68f2043b1dc4595315bbc7d3b1";
const DISCORD_APP_ID = "1578270837604098129";

function hexBytes(h) {
	const out = new Uint8Array(h.length / 2);
	for (let i = 0; i < out.length; i++) out[i] = parseInt(h.substr(i * 2, 2), 16);
	return out;
}

async function discordVerified(request, raw) {
	const sig = request.headers.get("X-Signature-Ed25519");
	const ts = request.headers.get("X-Signature-Timestamp");
	if (!sig || !ts) return false;
	const data = new TextEncoder().encode(ts + raw);
	for (const alg of [{ name: "Ed25519" }, { name: "NODE-ED25519", namedCurve: "NODE-ED25519" }]) {
		try {
			const key = await crypto.subtle.importKey("raw", hexBytes(DISCORD_PUBLIC_KEY), alg, false, ["verify"]);
			return await crypto.subtle.verify(alg.name, key, hexBytes(sig), data);
		} catch (e) {
			// try the next name of the algorithm
		}
	}
	return false;
}

async function discordAnswer(env, interaction, question) {
	const uid = interaction.member?.user?.id || interaction.user?.id || "x";
	let text;
	try {
		const stub = env.STORE.get(env.STORE.idFromName("main"));
		const r = await Promise.race([stub.fetch("https://do.internal/__discord_ai", { method: "POST", body: JSON.stringify({ uid, question }) }), new Promise((_, no) => setTimeout(() => no(new Error("slow")), 26000))]);
		const j = await r.json().catch(() => ({}));
		text = j.text || j.error || "حصل خطأ، جرّب تاني.";
	} catch (e) {
		text = "حصل خطأ، جرّب تاني بعد شوية.";
	}
	const head = `**السؤال:** ${question.slice(0, 200)}\n\n`;
	const full = head + text;
	const parts = [];
	for (let i = 0; i < full.length && parts.length < 4; i += 1900) parts.push(full.slice(i, i + 1900));
	const base = `https://discord.com/api/v10/webhooks/${DISCORD_APP_ID}/${interaction.token}`;
	const send = (url, method, content) =>
		fetch(url, { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify({ content, allowed_mentions: { parse: [] } }) });
	await send(base + "/messages/@original", "PATCH", parts[0]);
	for (const part of parts.slice(1)) await send(base, "POST", part);
}

async function discordInteraction(request, env, ctx) {
	const raw = await request.text();
	if (!(await discordVerified(request, raw))) return new Response("bad request signature", { status: 401 });
	const it = JSON.parse(raw);
	if (it.type === 1) return Response.json({ type: 1 });
	if (it.type === 2) {
		const question = String(it.data?.options?.find((o) => o.name === "question")?.value || "").trim();
		ctx.waitUntil(discordAnswer(env, it, question));
		return Response.json({ type: 5 });
	}
	return Response.json({ type: 4, data: { content: "؟" } });
}

const GUARD_PROMPT = "You are the moderator of \"Koma\", an Arabic manga/manhwa community on Discord. Members write Egyptian, Gulf, Levantine and standard Arabic, English and Franco-Arabic.\nClassify ONE message. Reply with JSON only: {\"v\":\"ok|insult|hate|sexual|spam|scam\",\"s\":0-3}.\n- ok: normal chat, friendly banter, manga talk, mild slang, discussing a character who swears, quoting a title.\n- insult: swearing or insulting a person (including disguised spellings, dots, spaces, Franco-Arabic, mothers/religion insults).\n- hate: racism, sectarian hate, threats, harassment.\n- sexual: explicit sexual content or requests, links to porn.\n- spam: repeated flooding, mass pings, begging for follow/join, unrelated advertising.\n- scam: phishing, fake giveaways, malicious or token-stealing links, selling accounts.\ns: 1 mild, 2 clear, 3 severe. When unsure answer ok. Never punish a message just because it contains a manga title or a quoted line.";

async function discordGuard(request, env) {
	if (!env.GUARD_KEY || request.headers.get("X-Guard") !== env.GUARD_KEY) return new Response("no", { status: 403 });
	const { text } = await request.json().catch(() => ({}));
	const msg = String(text || "").slice(0, 600);
	if (!msg.trim() || !env.AI_KEY) return Response.json({ v: "ok", s: 0 });
	const payload = {
		systemInstruction: { parts: [{ text: GUARD_PROMPT }] },
		contents: [{ role: "user", parts: [{ text: msg }] }],
		generationConfig: { temperature: 0, maxOutputTokens: 60, responseMimeType: "application/json" },
	};
	for (const model of ["gemini-flash-lite-latest", "gemini-2.5-flash-lite", "gemini-flash-latest"]) {
		try {
			const r = await fetch("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + encodeURIComponent(env.AI_KEY), {
				method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload), signal: AbortSignal.timeout(12000),
			});
			if (!r.ok) continue;
			const data = await r.json();
			const out = (data.candidates?.[0]?.content?.parts || []).filter((x) => !x.thought).map((x) => x.text || "").join("");
			const j = JSON.parse(out.slice(out.indexOf("{"), out.lastIndexOf("}") + 1));
			const v = ["ok", "insult", "hate", "sexual", "spam", "scam"].includes(j.v) ? j.v : "ok";
			return Response.json({ v, s: Math.max(0, Math.min(3, Number(j.s) || 0)) });
		} catch (e) {}
	}
	return Response.json({ v: "ok", s: 0, err: true });
}

export default {
	async fetch(request, env, ctx) {
		const url = new URL(request.url);
		if (url.pathname === "/discord/guard" && request.method === "POST") return discordGuard(request, env);
		if (url.pathname === "/discord/interactions" && request.method === "POST") {
			return discordInteraction(request, env, ctx);
		}
		if (!url.pathname.startsWith("/api/") && !url.pathname.startsWith("/auth/")) {
			return new Response("Koma", { status: 200 });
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
		if (pathname.startsWith("/auth/") && m === "GET") return this.oauth(request);
		if (pathname === "/api/oauth/exchange" && m === "POST") return this.oauthExchange(await body(request));
		if (pathname === "/api/badges" && m === "POST") return this.badges(await body(request));
		if (pathname === "/api/status" && m === "GET") {
			// copies from before the rename do not send this header: they stop and are pointed to the new app
			if (request.headers.get("X-Koma") !== "1") {
				return json({
					maintenance: true,
					message: "تم تغيير اسم التطبيق إلى Koma. حمّل النسخة الجديدة من الموقع: manga-koma.pages.dev ثم احذف النسخة القديمة.",
				});
			}
			return json((await this.s.get("maintenance")) || { maintenance: false });
		}
		// only the Worker itself can reach this one: the outer fetch below never forwards a path that is not /api/
		if (pathname === "/__discord_ai" && m === "POST") return this.discordAsk(await body(request));
		const imgm = pathname.match(/^\/api\/img\/(avatar|cover)\/([A-Za-z0-9_.-]{1,32})$/);
		if (imgm && m === "GET") return this.imageGet(imgm[1], imgm[2].toLowerCase());
		const session = await this.session(request);
		if (pathname === "/api/me" && m === "GET") return json({ user: await this.view(session.u) });
		if (pathname === "/api/quota" && m === "GET") return this.quota(session.u, {});
		if (pathname === "/api/quota" && m === "POST") return this.quota(session.u, await body(request));
		if (pathname === "/api/logout" && m === "POST") {
			await this.s.delete("t:" + session.token);
			return json({ ok: true });
		}
		if (pathname === "/api/badge" && m === "POST") return this.claimBadge(session.u, await body(request));
		if (pathname === "/api/progress" && m === "GET") return this.getProgress(session.u);
		if (pathname === "/api/progress" && m === "PUT") return this.putProgress(session.u, await body(request));
		if (pathname === "/api/progress" && m === "DELETE") return this.deleteProgress(session.u);
		if (pathname === "/api/sync" && m === "GET") return this.syncInfo();
		if (pathname === "/api/backup" && m === "GET") return this.listBackups(session.u);
		const bm = pathname.match(/^\/api\/backup\/([a-z][a-z0-9-]{0,31})$/);
		if (bm && m === "GET") return this.blobGet(await this.backupPrefix(bm[1]), session.u);
		if (bm && m === "PUT") return this.blobPut(await this.backupPrefix(bm[1]), session.u, await body(request));
		if (bm && m === "DELETE") return this.blobDelete(await this.backupPrefix(bm[1]), session.u);
		if (pathname === "/api/history" && m === "GET") return this.listHistory(session.u, searchParams);
		if (pathname === "/api/history" && m === "PUT") return this.putHistory(session.u, null, await body(request));
		if (pathname === "/api/history" && m === "POST") return this.pushHistory(session.u, await body(request));
		if (pathname === "/api/history" && m === "DELETE") return this.clearHistory(session.u);
		const hm = pathname.match(/^\/api\/history\/(w[0-9a-f]{8,40})$/);
		if (hm && m === "GET") return this.getHistory(session.u, hm[1]);
		if (hm && m === "PUT") return this.putHistory(session.u, hm[1], await body(request));
		if (hm && m === "DELETE") return this.deleteHistory(session.u, hm[1]);
		if (pathname === "/api/profile" && m === "POST") return this.editProfile(session.u, await body(request));
		if (pathname === "/api/account/rename" && m === "POST") return this.renameAccount(session.u, await body(request));
		if (pathname === "/api/account/delete" && m === "POST") return this.deleteAccount(session.u, await body(request));
		const imm = pathname.match(/^\/api\/profile\/image\/(avatar|cover)$/);
		if (imm && m === "PUT") return this.imagePut(session.u, imm[1], request);
		if (imm && m === "DELETE") return this.imageDelete(session.u, imm[1]);
		if (pathname === "/api/stats" && m === "PUT") return this.putStats(session.u, await body(request));
		if (pathname === "/api/whois" && m === "GET") return this.whois(searchParams.get("display") || "");
		if (pathname === "/api/dm" && m === "GET") return this.conversations(session.u);
		if (pathname === "/api/notifications" && m === "GET") return this.notifications(session.u, Number(searchParams.get("after") || 0));
		const um = pathname.match(/^\/api\/users\/([A-Za-z0-9_.-]{1,32})(\/follow)?$/);
		if (um) {
			const target = um[1].toLowerCase();
			if (!um[2] && m === "GET") return this.profile(session.u, target);
			if (um[2] && m === "POST") return this.follow(session.u, target, true);
			if (um[2] && m === "DELETE") return this.follow(session.u, target, false);
		}
		const dm = pathname.match(/^\/api\/dm\/([A-Za-z0-9_.-]{1,32})$/);
		if (dm) {
			const other = dm[1].toLowerCase();
			if (m === "GET") return this.dmMessages(session.u, other, searchParams.get("after"));
			if (m === "POST") return this.dmSend(session.u, other, await body(request));
		}
		const wm = pathname.match(/^\/api\/works\/(w[0-9a-f]{8,40})\/(rating|comments)$/);
		if (wm) {
			if (wm[2] === "rating") {
				if (m === "GET") return this.getRating(session.u, wm[1]);
				if (m === "PUT") return this.setRating(session.u, wm[1], await body(request));
				if (m === "DELETE") return this.setRating(session.u, wm[1], { value: 0 });
			} else {
				if (m === "GET") return this.listComments(session.u, wm[1], searchParams);
				if (m === "POST") return this.postComment(session.u, wm[1], await body(request));
			}
		}
		if (pathname === "/api/works/resolve" && m === "POST") return this.resolveWork(await body(request));
		if (pathname === "/api/top" && m === "GET") return this.topRated(searchParams.get("sort"));
		const cm = pathname.match(/^\/api\/comments\/(w[0-9a-f]{8,40}\.[0-9a-z]+)(\/vote)?$/);
		if (cm) {
			if (cm[2] && m === "PUT") return this.voteComment(session.u, cm[1], await body(request));
			if (!cm[2] && m === "PATCH") return this.editComment(session.u, cm[1], await body(request));
			if (!cm[2] && m === "DELETE") return this.deleteComment(session.u, cm[1]);
		}
		if (pathname === "/api/ai" && m === "POST") return this.ai(session.u, await body(request));
		if (pathname === "/api/groups" && m === "GET") return this.listGroups(session.u);
		if (pathname === "/api/groups" && m === "POST") return this.createGroup(session.u, await body(request));
		const gm = pathname.match(/^\/api\/groups\/([a-z0-9]{1,40})(\/messages(?:\/(\d{1,12}))?)?$/);
		if (gm) {
			const [, gid, msgs, seq] = gm;
			if (!msgs && m === "DELETE") return this.deleteGroup(session.u, gid);
			if (msgs && !seq && m === "GET") return this.getMessages(gid, searchParams.get("after"));
			if (msgs && !seq && m === "POST") return this.postMessage(session.u, gid, await body(request));
			if (msgs && seq && m === "DELETE") return this.deleteMessage(session.u, gid, Number(seq));
		}
		if (pathname.startsWith("/api/admin/")) {
			if (session.u !== ADMIN) throw new HttpError(403, "Admins only");
			if (pathname === "/api/admin/users" && m === "GET") return this.users(searchParams.get("q") || "");
			if (pathname === "/api/admin/pro" && m === "POST") return this.grant(await body(request));
			if (pathname === "/api/admin/delete" && m === "POST") return this.adminDelete(await body(request));
			if (pathname === "/api/admin/maintenance" && m === "POST") {
				const { on, message } = await body(request);
				const st = { maintenance: !!on, message: String(message || "").slice(0, 500) || null, t: Date.now() };
				await this.s.put("maintenance", st);
				return json(st);
			}
		}
		throw new HttpError(404, "Not found");
	}

	// --- accounts ---

	async register({ username, password }) {
		const name = checkName(username);
		checkPassword(password);
		const key = name.toLowerCase();
		if (key === ADMIN || /^(dc|gg)\./.test(key)) throw new HttpError(409, "This username is taken");
		if (await this.s.get("u:" + key)) throw new HttpError(409, "This username is taken");
		const salt = randomHex(16);
		await this.s.put("u:" + key, {
			name,
			salt,
			hash: await hashPassword(password, salt),
			pro: null,
			// the id kone's progress server files this account's data under: a username can change, this cannot
			uid: randomHex(12),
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
				await this.s.put("u:" + ADMIN, { name: ADMIN, salt: "", hash: "", pro: null, uid: randomHex(12), created: Date.now() });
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

	// --- sign in with Discord or Google: the browser comes back here, the app trades a one-time code for a token ---

	oauthPage(target, message) {
		const safe = String(target).replace(/&/g, "&amp;").replace(/"/g, "&quot;");
		const html = '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">' +
			"<title>Koma</title><body style=\"font-family:sans-serif;text-align:center;padding:48px 16px\">" +
			"<p>" + message + "</p><p><a href=\"" + safe + "\" style=\"font-size:20px\">فتح Koma</a></p>" +
			"<script>location.href=" + JSON.stringify(target) + "</script></body>";
		return new Response(html, { status: 200, headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } });
	}

	oauthConfig(p) {
		const base = "https://mango-accounts.adhm60160.workers.dev/auth/" + p + "/callback";
		if (p === "discord") {
			if (!this.env.DISCORD_CLIENT_SECRET) return null;
			return {
				id: "1578270837604098129",
				secret: this.env.DISCORD_CLIENT_SECRET,
				redirect: base,
				authorize: "https://discord.com/oauth2/authorize",
				scope: "identify",
				token: "https://discord.com/api/oauth2/token",
				info: "https://discord.com/api/users/@me",
				prefix: "dc.",
			};
		}
		if (p === "google") {
			if (!this.env.GOOGLE_CLIENT_ID || !this.env.GOOGLE_CLIENT_SECRET) return null;
			return {
				id: this.env.GOOGLE_CLIENT_ID,
				secret: this.env.GOOGLE_CLIENT_SECRET,
				redirect: base,
				authorize: "https://accounts.google.com/o/oauth2/v2/auth",
				scope: "openid profile",
				token: "https://oauth2.googleapis.com/token",
				info: "https://openidconnect.googleapis.com/v1/userinfo",
				prefix: "gg.",
			};
		}
		return null;
	}

	async oauth(request) {
		const url = new URL(request.url);
		const parts = url.pathname.split("/").filter(Boolean);
		const p = parts[1];
		const step = parts[2];
		const cfg = this.oauthConfig(p);
		if (!cfg) return this.oauthPage("koma://oauth?error=not_configured", "هذه الطريقة غير مفعّلة بعد");
		if (step === "start") {
			const challenge = url.searchParams.get("challenge") || "";
			if (!/^[0-9a-f]{64}$/.test(challenge)) throw new HttpError(400, "Bad request");
			const state = randomHex(16);
			await this.s.put("os:" + state, { p, ch: challenge, exp: Date.now() + 10 * 60 * 1000 });
			const q = new URLSearchParams({
				client_id: cfg.id,
				redirect_uri: cfg.redirect,
				response_type: "code",
				scope: cfg.scope,
				state,
			});
			if (p === "google") q.set("prompt", "select_account");
			return new Response(null, { status: 302, headers: { Location: cfg.authorize + "?" + q.toString(), "Cache-Control": "no-store" } });
		}
		if (step !== "callback") throw new HttpError(404, "Not found");
		const state = url.searchParams.get("state") || "";
		const st = await this.s.get("os:" + state);
		if (st) await this.s.delete("os:" + state);
		if (!st || st.exp < Date.now() || st.p !== p) return this.oauthPage("koma://oauth?error=expired", "انتهت المحاولة، ارجع للتطبيق وجرّب تاني");
		const code = url.searchParams.get("code");
		if (!code) return this.oauthPage("koma://oauth?error=denied", "تم إلغاء تسجيل الدخول");
		let profile;
		try {
			const tr = await fetch(cfg.token, {
				method: "POST",
				headers: { "Content-Type": "application/x-www-form-urlencoded", "User-Agent": "Koma (https://mango-accounts.adhm60160.workers.dev, 1.0)" },
				body: new URLSearchParams({
					client_id: cfg.id,
					client_secret: cfg.secret,
					grant_type: "authorization_code",
					code,
					redirect_uri: cfg.redirect,
				}).toString(),
			});
			const tj = await tr.json();
			if (!tr.ok || !tj.access_token) throw new Error("token");
			const ir = await fetch(cfg.info, {
				headers: { Authorization: "Bearer " + tj.access_token, "User-Agent": "Koma (https://mango-accounts.adhm60160.workers.dev, 1.0)" },
			});
			const ij = await ir.json();
			const pid = String(p === "google" ? ij.sub || "" : ij.id || "");
			if (!ir.ok || !/^[0-9A-Za-z_-]{3,24}$/.test(pid)) throw new Error("info");
			const shown = String((p === "google" ? ij.name : ij.global_name || ij.username) || "").trim().slice(0, 32);
			profile = { pid, shown };
		} catch (e) {
			return this.oauthPage("koma://oauth?error=failed", "تعذّر تسجيل الدخول، ارجع للتطبيق وجرّب تاني");
		}
		const original = cfg.prefix + profile.pid;
		let key = (await this.s.get("o:" + original)) || original;
		if (!(await this.s.get("u:" + key))) {
			key = original;
			const nm = profile.shown || (p === "google" ? "Google" : "Discord");
			// the hash can never match a password hash, so these accounts only sign in through the provider
			await this.s.put("u:" + key, { name: key, salt: "", hash: "!", pro: null, display: nm, uid: randomHex(12), created: Date.now(), oauth: p, ogk: original });
		}
		const one = randomHex(24);
		await this.s.put("oc:" + one, { u: key, ch: st.ch, exp: Date.now() + 2 * 60 * 1000 });
		return this.oauthPage("koma://oauth?code=" + one, "تم تسجيل الدخول، رجّعك لـ Koma...");
	}

	async oauthExchange({ code, verifier }) {
		const c = String(code || "");
		if (!/^[0-9a-f]{48}$/.test(c)) throw new HttpError(400, "Bad request");
		const rec = await this.s.get("oc:" + c);
		if (rec) await this.s.delete("oc:" + c);
		if (!rec || rec.exp < Date.now()) throw new HttpError(401, "Sign in again");
		const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(String(verifier || "")));
		const hex = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
		if (!safeEqual(hex, rec.ch)) throw new HttpError(401, "Sign in again");
		return this.issue(rec.u);
	}

	// --- changing the username and deleting accounts: every record that points at the account is moved or removed ---

	async renameAccount(key, { username }) {
		if (key === ADMIN) throw new HttpError(403, "The admin account cannot be renamed");
		const name = checkName(username);
		const nk = name.toLowerCase();
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		if (nk === key) {
			user.name = name;
			await this.s.put("u:" + key, user);
			return json({ user: await this.view(key) });
		}
		if (nk === ADMIN || /^(dc|gg)\./.test(nk) || (await this.s.get("u:" + nk))) {
			throw new HttpError(409, "This username is taken");
		}
		const all = await this.s.list();
		const puts = {};
		const dels = [];
		const convId = (id) => {
			const ids = id.split("|");
			if (!ids.includes(key)) return id;
			return this.convId(...ids.map((x) => (x === key ? nk : x)));
		};
		for (const [k, v] of all) {
			const p = k.split(":");
			let nkk = k;
			let nv = v;
			switch (p[0]) {
				case "u":
					if (p.length === 2 && p[1] === key) {
						nkk = "u:" + nk;
						nv = { ...v, name };
					}
					break;
				case "p":
				case "dl":
				case "n":
				case "l":
					if (p[1] === key) {
						p[1] = nk;
						nkk = p.join(":");
					}
					break;
				// kone's saved copy and its history records are still keyed by the name on this server until they
				// are moved to the progress server, and a rename must not leave them behind under the old one
				case "h":
				case "hx":
				case "hc":
				case "ht":
					if (p[1] === key) {
						p[1] = nk;
						nkk = p.join(":");
					}
					break;
				case "bk":
					if (p[2] === key) {
						p[2] = nk;
						nkk = p.join(":");
					}
					break;
				case "im":
					if (p[2] === key) {
						p[2] = nk;
						nkk = p.join(":");
					}
					break;
				case "ci":
				case "f":
					if (p[1] === key) p[1] = nk;
					if (p[2] === key) p[2] = nk;
					nkk = p.join(":");
					if (p[0] === "ci" && v && v.other === key) nv = { ...v, other: nk };
					break;
				case "r":
					if (p.length === 2 && p[1] === key) p[1] = nk;
					if (p.length === 3 && p[2] === key) p[2] = nk;
					nkk = p.join(":");
					break;
				case "cv":
					if (p[2] === key) {
						p[2] = nk;
						nkk = p.join(":");
					}
					break;
				case "t":
				case "cmt":
					if (v && v.u === key) nv = { ...v, u: nk };
					break;
				case "b":
				case "o":
					if (v === key) nv = nk;
					break;
				case "m":
					if (v && v.u === key) nv = { ...v, u: nk, name };
					break;
				case "g":
					if (v && v.owner === key) nv = { ...v, owner: nk, ownerName: name };
					break;
				case "dm":
					nkk = ["dm", convId(p[1]), ...p.slice(2)].join(":");
					if (v && v.u === key) nv = { ...v, u: nk };
					break;
				case "c":
					nkk = "c:" + convId(p[1]);
					break;
			}
			if (nkk !== k) dels.push(k);
			if (nkk !== k || nv !== v) puts[nkk] = nv;
		}
		const entries = Object.entries(puts);
		for (let i = 0; i < entries.length; i += 100) await this.s.put(Object.fromEntries(entries.slice(i, i + 100)));
		for (let i = 0; i < dels.length; i += 100) await this.s.delete(dels.slice(i, i + 100));
		const moved = await this.s.get("u:" + nk);
		if (moved && moved.oauth) {
			// signing in through the provider again must land here, not create a new account
			const og = moved.ogk || key;
			moved.ogk = og;
			await this.s.put({ ["u:" + nk]: moved, ["o:" + og]: nk });
		}
		return json({ user: await this.view(nk) });
	}

	async deleteAccount(key, { password, confirm }) {
		if (key === ADMIN) throw new HttpError(403, "The admin account cannot be deleted");
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		if (user.oauth) {
			if (confirm !== "DELETE") throw new HttpError(400, "Confirm the deletion");
		} else if (!safeEqual(await hashPassword(String(password || ""), user.salt), user.hash)) {
			throw new HttpError(403, "Wrong password");
		}
		await this.purgeAccount(key);
		return json({ ok: true });
	}

	async adminDelete({ username }) {
		const key = String(username || "").trim().toLowerCase();
		if (!key || key === ADMIN) throw new HttpError(403, "This account cannot be deleted");
		if (!(await this.s.get("u:" + key))) throw new HttpError(404, "No such user");
		await this.purgeAccount(key);
		return json({ ok: true });
	}

	async purgeAccount(key) {
		const all = await this.s.list();
		const record = all.get("u:" + key) || null;
		const del = [];
		const upd = {};
		const bump = {};
		const goneGroups = new Set();
		for (const [k, v] of all) if (k.startsWith("g:") && v && v.owner === key) goneGroups.add(k.slice(2));
		for (const [k, v] of all) {
			const p = k.split(":");
			switch (p[0]) {
				case "u":
				case "p":
				case "dl":
				case "n":
				case "l":
					if (p[1] === key) del.push(k);
					break;
				// kone's saved copy and history records, while they still live here
				case "h":
				case "hx":
				case "hc":
				case "ht":
					if (p[1] === key) del.push(k);
					break;
				case "bk":
					if (p[2] === key) del.push(k);
					break;
				case "im":
				case "cv":
					if (p[2] === key) del.push(k);
					break;
				case "ci":
					if (p[1] === key || p[2] === key) del.push(k);
					break;
				case "f":
					if (p[1] === key) {
						del.push(k);
						(bump[p[2]] ||= { followers: 0, following: 0 }).followers -= 1;
					} else if (p[2] === key) {
						del.push(k);
						(bump[p[1]] ||= { followers: 0, following: 0 }).following -= 1;
					}
					break;
				case "r":
					if ((p.length === 2 && p[1] === key) || (p.length === 3 && p[2] === key)) del.push(k);
					break;
				case "t":
					if (v && v.u === key) del.push(k);
					break;
				case "b":
				case "o":
					if (v === key) del.push(k);
					break;
				case "cmt":
					if (v && v.u === key && !v.deleted) upd[k] = { ...v, deleted: true, body: "" };
					break;
				case "m":
					if (goneGroups.has(p[1]) || (v && v.u === key)) del.push(k);
					break;
				case "g":
					if (goneGroups.has(p[1])) del.push(k);
					break;
				case "dm":
				case "c":
					if (p[1].split("|").includes(key)) del.push(k);
					break;
			}
		}
		for (const [other, d] of Object.entries(bump)) {
			const rec = all.get("u:" + other);
			if (!rec || del.includes("u:" + other)) continue;
			upd["u:" + other] = {
				...rec,
				followers: Math.max(0, (rec.followers || 0) + d.followers),
				following: Math.max(0, (rec.following || 0) + d.following),
			};
		}
		const entries = Object.entries(upd);
		for (let i = 0; i < entries.length; i += 100) await this.s.put(Object.fromEntries(entries.slice(i, i + 100)));
		for (let i = 0; i < del.length; i += 100) await this.s.delete(del.slice(i, i + 100));
		// kone keeps the account's reading positions and saved copy on its own server: deleting the account has
		// to reach that server too, or the data outlives the account it belonged to
		await this.purgeProgress(record?.uid || "");
	}

	async purgeProgress(uid) {
		const base = String(this.env.PROGRESS_URL || "").replace(/\/+$/, "");
		if (!base || !uid || !this.env.PROGRESS_KEY) return;
		try {
			await fetch(base + "/internal/purge", {
				method: "POST",
				headers: { "Content-Type": "application/json", "X-Progress-Key": this.env.PROGRESS_KEY },
				body: JSON.stringify({ uid }),
				signal: AbortSignal.timeout(10000),
			});
		} catch (e) {
			// the account is gone either way; a failure here leaves kone's data behind until the purge is run
			// again, and it never stops a deletion from finishing
		}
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

	// Chapters a person may download per day: 70, twice that on a monthly plan, ten times on a yearly one.
	async quota(key, { use }) {
		const v = await this.view(key);
		const limit = v.isAdmin ? 0 : v.pro ? (v.proPlan === "yearly" ? 700 : v.proPlan === "monthly" ? 140 : 70) : 70;
		const day = new Date(Date.now() + 2 * 3600e3).toISOString().slice(0, 10);
		const k = "dl:" + key + ":" + day;
		let used = (await this.s.get(k)) || 0;
		const want = Math.max(0, Math.min(5000, Math.floor(Number(use) || 0)));
		let granted = 0;
		if (want) {
			granted = limit ? Math.max(0, Math.min(want, limit - used)) : want;
			used += granted;
			await this.s.put(k, used);
			await this.s.delete("dl:" + key + ":" + new Date(Date.now() + 2 * 3600e3 - 86400e3).toISOString().slice(0, 10));
		}
		return json({ limit: limit || null, used, remaining: limit ? Math.max(0, limit - used) : null, granted });
	}

	async view(key) {
		let user = await this.s.get("u:" + key);
		// an account made before ids existed gets one on its first look; nothing else about it changes
		if (user && !user.uid) {
			user = { ...user, uid: randomHex(12) };
			await this.s.put("u:" + key, user);
		}
		const until = user?.pro?.until || 0;
		return {
			username: user?.name || key,
			uid: user?.uid || null,
			oauth: !!user?.oauth,
			isAdmin: key === ADMIN,
			pro: key === ADMIN || until > Date.now(),
			display: user?.display || null,
			proPlan: user?.pro?.plan || null,
			proUntil: until || null,
		};
	}

	// --- saved blobs: a backup split into pieces small enough for storage ---
	// "p:" is the original slot behind /api/progress (Koma's backup). Other slots live under "bk:<slot>:".

	async blobGet(prefix, key) {
		const meta = await this.s.get(prefix + key);
		if (!meta) return json({ data: null, updated: null });
		const keys = Array.from({ length: meta.n }, (_, i) => `${prefix}${key}:${i}`);
		const parts = await this.s.get(keys);
		const data = keys.map((k) => parts.get(k) || "").join("");
		return json({ data, updated: meta.updated });
	}

	async blobDelete(prefix, key) {
		const meta = await this.s.get(prefix + key);
		if (meta) await this.s.delete([prefix + key, ...Array.from({ length: meta.n }, (_, i) => `${prefix}${key}:${i}`)]);
		return json({ ok: true });
	}

	async blobPut(prefix, key, { data }) {
		if (typeof data !== "string" || data.length === 0) throw new HttpError(400, "Nothing to save");
		if (data.length > MAX_PROGRESS) throw new HttpError(413, "Too large");
		const old = await this.s.get(prefix + key);
		const n = Math.ceil(data.length / CHUNK);
		const entries = {};
		for (let i = 0; i < n; i++) entries[`${prefix}${key}:${i}`] = data.slice(i * CHUNK, (i + 1) * CHUNK);
		const updated = Date.now();
		entries[prefix + key] = { n, updated };
		// put() takes at most 128 keys at once
		const all = Object.entries(entries);
		for (let i = 0; i < all.length; i += 100) await this.s.put(Object.fromEntries(all.slice(i, i + 100)));
		if (old && old.n > n) {
			await this.s.delete(Array.from({ length: old.n - n }, (_, i) => `${prefix}${key}:${n + i}`));
		}
		return json({ ok: true, updated });
	}

	// The original slot, unchanged: Koma saves its backup here and reads it back.
	async getProgress(key) {
		return this.blobGet("p:", key);
	}

	async deleteProgress(key) {
		return this.blobDelete("p:", key);
	}

	async putProgress(key, payload) {
		return this.blobPut("p:", key, payload);
	}

	// kone's tachibk backup gets its own slot, so the two apps stop overwriting each other.
	async backupPrefix(slot) {
		if (!BACKUP_SLOTS.includes(slot)) throw new HttpError(404, "Unknown backup slot");
		return "bk:" + slot + ":";
	}

	async listBackups(key) {
		const names = ["progress", ...BACKUP_SLOTS];
		const prefixed = (n) => (n === "progress" ? "p:" : "bk:" + n + ":") + key;
		const metas = await this.s.get(names.map(prefixed));
		return json({
			slots: names.map((n) => {
				const meta = metas.get(prefixed(n));
				return { name: n, updated: meta?.updated || null, chunks: meta?.n || 0 };
			}),
		});
	}

	// --- reading history: one record per work, newest first ---

	async syncInfo() {
		return json({
			version: 2,
			slots: ["progress", ...BACKUP_SLOTS],
			history: { max_records: HISTORY_MAX, page_max: HISTORY_PAGE_MAX, bulk_max: HISTORY_BULK },
			limits: { max_blob_bytes: MAX_PROGRESS, chunk_bytes: CHUNK },
		});
	}

	async getHistory(key, work) {
		const record = await this.s.get("h:" + key + ":" + work);
		if (!record) throw new HttpError(404, "No history for this work");
		return json({ record });
	}

	async listHistory(key, params) {
		const asked = Math.floor(Number(params.get("limit")) || HISTORY_PAGE);
		const limit = Math.max(1, Math.min(HISTORY_PAGE_MAX, asked));
		const since = Math.floor(Number(params.get("since")) || 0);
		const index = "hx:" + key + ":";
		const opts = { prefix: index, limit };
		// the index runs newest first, so "changed since" is everything before that point
		if (since > 0) opts.end = index + invTime(since - 1) + ":";
		const cursor = String(params.get("cursor") || "");
		if (cursor) {
			// start after the row the last page ended on
			opts.start = index + cursor;
			opts.limit = limit + 1;
		}
		const page = await this.s.list(opts);
		const rows = [...page.entries()];
		if (cursor && rows.length && rows[0][0] === opts.start) rows.shift();
		rows.length = Math.min(rows.length, limit);
		const records = await this.recordsFor(key, rows.map(([, work]) => work));
		const next = rows.length === limit ? rows[rows.length - 1][0].slice(index.length) : null;
		const out = { records, next };
		if (since > 0) out.deleted = await this.tombstones(key, since);
		return json(out);
	}

	async recordsFor(key, works) {
		if (!works.length) return [];
		const found = await this.s.get(works.map((w) => "h:" + key + ":" + w));
		return works.map((w) => found.get("h:" + key + ":" + w)).filter(Boolean);
	}

	async putHistory(key, pathWork, payload) {
		const record = await historyRecord(payload, pathWork);
		return json(await this.saveHistory(key, record));
	}

	async pushHistory(key, payload) {
		const list = Array.isArray(payload) ? payload : Array.isArray(payload?.records) ? payload.records : null;
		if (!list) throw new HttpError(400, "Send {records: [...]}");
		if (list.length > HISTORY_BULK) throw new HttpError(413, "Too many records in one call");
		const saved = [];
		let stale = 0;
		// one at a time: the count of records has to stay right
		for (const item of list) {
			const done = await this.saveHistory(key, await historyRecord(item, null));
			if (done.stale) stale++;
			else saved.push(done.record);
		}
		return json({ saved: saved.length, stale, records: saved });
	}

	async saveHistory(key, record) {
		const idKey = "h:" + key + ":" + record.work_id;
		const old = await this.s.get(idKey);
		// the newest client timestamp wins: an older push never overwrites a newer read
		if (old && old.updated_at > record.updated_at) return { record: old, stale: true };
		const now = Date.now();
		const stored = { ...record, title: record.title || old?.title || null, created_at: old?.created_at || now, server_updated_at: now };
		if (old) await this.s.delete("hx:" + key + ":" + invTime(old.server_updated_at) + ":" + record.work_id);
		await this.s.put({ [idKey]: stored, ["hx:" + key + ":" + invTime(now) + ":" + record.work_id]: record.work_id });
		if (!old) {
			const count = ((await this.s.get("hc:" + key)) || 0) + 1;
			await this.s.put("hc:" + key, count);
			if (count > HISTORY_MAX) await this.trimHistory(key, count - HISTORY_MAX);
		}
		return { record: stored, stale: false };
	}

	async trimHistory(key, over) {
		const index = "hx:" + key + ":";
		const oldest = await this.s.list({ prefix: index, reverse: true, limit: Math.min(over, 200) });
		const keys = [];
		for (const [k, work] of oldest) keys.push(k, "h:" + key + ":" + work);
		if (keys.length) await this.s.delete(keys);
		await this.s.put("hc:" + key, HISTORY_MAX);
	}

	async deleteHistory(key, work) {
		const record = await this.s.get("h:" + key + ":" + work);
		if (record) {
			await this.s.delete(["h:" + key + ":" + work, "hx:" + key + ":" + invTime(record.server_updated_at) + ":" + work]);
			const count = (await this.s.get("hc:" + key)) || 0;
			await this.s.put("hc:" + key, Math.max(0, count - 1));
		}
		// a tombstone tells the other device the record went away
		const now = Date.now();
		await this.s.put("ht:" + key + ":" + invTime(now) + ":" + work, { work_id: work, deleted_at: now });
		await this.pruneTombstones(key);
		return json({ ok: true });
	}

	async clearHistory(key) {
		const index = "hx:" + key + ":";
		let deleted = 0;
		for (;;) {
			const page = await this.s.list({ prefix: index, limit: 100 });
			if (page.size === 0) break;
			const keys = [];
			for (const [k, work] of page) keys.push(k, "h:" + key + ":" + work);
			await this.s.delete(keys);
			deleted += page.size;
			if (deleted >= HISTORY_MAX) break;
		}
		await this.s.delete("hc:" + key);
		return json({ ok: true, deleted });
	}

	async tombstones(key, since) {
		const index = "ht:" + key + ":";
		const page = await this.s.list({ prefix: index, limit: 200, end: index + invTime(since - 1) + ":" });
		return [...page.values()];
	}

	async pruneTombstones(key) {
		const index = "ht:" + key + ":";
		const cutoff = Date.now() - TOMBSTONE_DAYS * DAY;
		const page = await this.s.list({ prefix: index, limit: 100, start: index + invTime(cutoff) });
		if (page.size) await this.s.delete([...page.keys()]);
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

	// --- ratings and comments on works (shared by title, whatever the source) ---

	async resolveWork({ id, title, cover, source, key }) {
		if (!/^w[0-9a-f]{8,40}$/.test(String(id))) throw new HttpError(400, "Bad work");
		const w = (await this.s.get("w:" + id)) || { id, count: 0, sum: 0, hist: Array(10).fill(0) };
		w.title = String(title || w.title || "").slice(0, 300);
		if (cover && /^https:\/\//i.test(String(cover))) w.cover = String(cover).slice(0, 1000);
		if (source) w.source = String(source).slice(0, 64);
		if (key) w.key = String(key).slice(0, 512);
		await this.s.put("w:" + id, w);
		return json({ ok: true });
	}

	ratingView(w, mine) {
		const count = w?.count || 0;
		const average = count ? w.sum / count / 2 : 0;
		const prior = 3.5, weight = 3;
		return {
			work_id: w?.id,
			count,
			average,
			bayesian: (prior * weight + average * count) / (weight + count),
			histogram: w?.hist || Array(10).fill(0),
			mine: mine ? mine / 2 : null,
		};
	}

	async getRating(me, id) {
		const w = (await this.s.get("w:" + id)) || { id, count: 0, sum: 0, hist: Array(10).fill(0) };
		const mine = await this.s.get(`r:${id}:${me}`);
		return json(this.ratingView({ ...w, id }, mine));
	}

	async setRating(me, id, { value }) {
		const v = Math.max(0, Math.min(10, Math.round(Number(value) || 0)));
		const w = (await this.s.get("w:" + id)) || { id, count: 0, sum: 0, hist: Array(10).fill(0) };
		const old = (await this.s.get(`r:${id}:${me}`)) || 0;
		if (old) {
			w.count -= 1;
			w.sum -= old;
			w.hist[old - 1] = Math.max(0, (w.hist[old - 1] || 0) - 1);
		}
		if (v) {
			w.count += 1;
			w.sum += v;
			w.hist[v - 1] = (w.hist[v - 1] || 0) + 1;
			await this.s.put(`r:${id}:${me}`, v);
		} else {
			await this.s.delete(`r:${id}:${me}`);
		}
		await this.s.put("w:" + id, w);
		return json(this.ratingView(w, v));
	}

	async topRated(sort) {
		const all = [...(await this.s.list({ prefix: "w:", limit: 2000 })).values()].filter((w) => w.count > 0 && w.title);
		const score = (w) => (3.5 * 3 + (w.sum / w.count / 2) * w.count) / (3 + w.count);
		all.sort(sort === "count" ? (a, b) => b.count - a.count : (a, b) => score(b) - score(a));
		return json({
			works: all.slice(0, 50).map((w) => ({
				work_id: w.id,
				title: w.title,
				cover: w.cover || null,
				count: w.count,
				average: w.sum / w.count / 2,
				score: score(w),
			})),
		});
	}

	async authorOf(key) {
		const u = await this.s.get("u:" + key);
		return u?.badge || u?.display || u?.name || key;
	}

	async commentView(me, c) {
		const [votes, mine] = [c.up || 0, await this.s.get(`cv:${c.id}:${me}`)];
		const au = c.deleted ? null : await this.s.get("u:" + c.u);
		const author = au ? au.display || au.name || c.u : "";
		return {
			username: au ? au.name || c.u : null,
			badge: au ? await this.plan(c.u) : null,
			avatar_v: au ? au.avV || 0 : 0,
			id: c.id,
			work_id: c.work,
			chapter_id: c.chapter ? String(c.chapter) : null,
			parent_id: c.parent || null,
			depth: c.depth || 0,
			author,
			body: c.deleted ? "" : c.body,
			is_spoiler: !!c.spoiler,
			lang: c.lang || null,
			created_at: new Date(c.t).toISOString(),
			up: votes,
			down: c.down || 0,
			score: votes - (c.down || 0),
			my_vote: mine || 0,
			is_mine: c.u === me,
			deleted: !!c.deleted,
			is_supporter: false,
		};
	}

	async listComments(me, id, params) {
		const chapter = params.get("chapter");
		const sort = params.get("sort") || "top";
		const limit = Math.min(50, Number(params.get("limit")) || 25);
		const offset = Math.max(0, Number(params.get("offset")) || 0);
		let all = [...(await this.s.list({ prefix: `cmt:${id}:`, limit: 1500 })).values()];
		all = all.filter((c) => (chapter ? String(c.chapter) === chapter : !c.chapter));
		const roots = all.filter((c) => !c.parent);
		roots.sort(sort === "new" ? (a, b) => b.t - a.t : (a, b) => (b.up || 0) - (b.down || 0) - ((a.up || 0) - (a.down || 0)) || b.t - a.t);
		const page = roots.slice(offset, offset + limit);
		const ids = new Set(page.map((c) => c.id));
		// replies of the roots on this page, oldest first
		const replies = all.filter((c) => c.parent).sort((a, b) => a.t - b.t);
		const keep = [...page];
		for (let changed = true; changed; ) {
			changed = false;
			for (const r of replies) {
				if (!ids.has(r.id) && ids.has(r.parent)) {
					ids.add(r.id);
					keep.push(r);
					changed = true;
				}
			}
		}
		const comments = [];
		for (const c of keep) comments.push(await this.commentView(me, c));
		return json({
			comments,
			total: all.filter((c) => !c.deleted).length,
			by_language: {},
			rules: { min_length: 2, max_length: 2000 },
		});
	}

	async postComment(me, id, { body: text, parent_id, is_spoiler, lang, chapter }) {
		const t = String(text || "").trim();
		if (t.length < 2) throw new HttpError(400, "Too short");
		if (t.length > 2000) throw new HttpError(400, "Too long");
		const rateKey = "r:" + me;
		const last = (await this.s.get(rateKey)) || 0;
		if (Date.now() - last < 1500) throw new HttpError(429, "Slow down");
		let depth = 0;
		if (parent_id) {
			const parent = await this.s.get(`cmt:${id}:${parent_id}`);
			if (!parent) throw new HttpError(404, "No such comment");
			depth = Math.min(3, (parent.depth || 0) + 1);
		}
		const now = Date.now();
		const cid = `${id}.${now.toString(36)}${randomHex(2)}`;
		const c = {
			id: cid, work: id, chapter: chapter ? Number(chapter) || null : null, parent: parent_id || null, depth,
			u: me, body: t, spoiler: !!is_spoiler, lang: lang ? String(lang).slice(0, 8) : null, t: now, up: 0, down: 0,
		};
		await this.s.put({ [rateKey]: now, [`cmt:${id}:${cid}`]: c });
		const author = await this.authorOf(me);
		if (!(await this.s.get("b:" + author))) await this.s.put("b:" + author, me);
		return json(await this.commentView(me, c));
	}

	async editComment(me, cid, { body: text }) {
		const id = cid.split(".")[0];
		const c = await this.s.get(`cmt:${id}:${cid}`);
		if (!c || c.deleted) throw new HttpError(404, "No such comment");
		if (c.u !== me) throw new HttpError(403, "Not yours");
		const t = String(text || "").trim();
		if (t.length < 2 || t.length > 2000) throw new HttpError(400, "Bad length");
		c.body = t;
		await this.s.put(`cmt:${id}:${cid}`, c);
		return json(await this.commentView(me, c));
	}

	async deleteComment(me, cid) {
		const id = cid.split(".")[0];
		const c = await this.s.get(`cmt:${id}:${cid}`);
		if (!c) return json({ ok: true });
		if (c.u !== me && me !== ADMIN) throw new HttpError(403, "Not yours");
		c.deleted = true;
		c.body = "";
		await this.s.put(`cmt:${id}:${cid}`, c);
		return json({ ok: true });
	}

	async voteComment(me, cid, { value }) {
		const id = cid.split(".")[0];
		const c = await this.s.get(`cmt:${id}:${cid}`);
		if (!c || c.deleted) throw new HttpError(404, "No such comment");
		const v = Math.sign(Number(value) || 0);
		const old = (await this.s.get(`cv:${cid}:${me}`)) || 0;
		if (old === 1) c.up = Math.max(0, (c.up || 0) - 1);
		if (old === -1) c.down = Math.max(0, (c.down || 0) - 1);
		if (v === 1) c.up = (c.up || 0) + 1;
		if (v === -1) c.down = (c.down || 0) + 1;
		if (v) await this.s.put(`cv:${cid}:${me}`, v);
		else await this.s.delete(`cv:${cid}:${me}`);
		await this.s.put(`cmt:${id}:${cid}`, c);
		return json(await this.commentView(me, c));
	}

	// --- profiles, following, private messages and notifications ---

	badgeOf(key, user) {
		if (key === ADMIN) return "admin";
		return user?.pro && user.pro.until > Date.now() ? user.pro.plan : null;
	}

	async editProfile(key, { display, bio }) {
		const user = await this.s.get("u:" + key);
		const d = String(display ?? "").trim();
		const b = String(bio ?? "").trim();
		if (d.length > 40) throw new HttpError(400, "Name: at most 40 characters");
		if (b.length > 300) throw new HttpError(400, "Bio: at most 300 characters");
		user.display = d || null;
		user.bio = b || null;
		await this.s.put("u:" + key, user);
		return this.profile(key, key);
	}

	async putStats(key, { manga, chapters, favourites, recent }) {
		const user = await this.s.get("u:" + key);
		user.stats = {
			manga: Math.max(0, Math.min(1e6, Number(manga) || 0)),
			chapters: Math.max(0, Math.min(1e7, Number(chapters) || 0)),
			favourites: Math.max(0, Math.min(1e6, Number(favourites) || 0)),
			recent: (Array.isArray(recent) ? recent : []).slice(0, 8).map((x) => String(x).slice(0, 80)),
			at: Date.now(),
		};
		await this.s.put("u:" + key, user);
		return json({ ok: true });
	}

	async whois(display) {
		const name = String(display).trim();
		const k = await this.s.get("b:" + name);
		if (k) return json({ username: k });
		// Comment names follow the username, so try it as one too (also without a "#tag" or "(…)" ending).
		const tries = [name, name.split("#")[0], name.split(" ")[0], name.replace(/\s*\(.*\)$/, "")]
			.map((x) => x.trim().toLowerCase())
			.filter((x) => /^[a-z0-9_.-]{1,32}$/.test(x));
		for (const t of [...new Set(tries)]) {
			if (await this.s.get("u:" + t)) return json({ username: t });
		}
		return json({ username: null });
	}

	// profile picture and cover: small JPEGs kept as they are, one per user and kind
	async imageGet(kind, key) {
		const buf = await this.s.get("im:" + kind + ":" + key);
		if (!buf) throw new HttpError(404, "No image");
		return new Response(buf, {
			headers: { "Content-Type": "image/jpeg", "Cache-Control": "public, max-age=31536000, immutable", "X-Content-Type-Options": "nosniff" },
		});
	}

	async imagePut(key, kind, request) {
		const buf = await request.arrayBuffer();
		if (buf.byteLength < 200 || buf.byteLength > 120000) throw new HttpError(413, "Image too large");
		const b = new Uint8Array(buf);
		if (!(b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff)) throw new HttpError(415, "JPEG only");
		const plan = await this.plan(key);
		// a profile picture needs a monthly or yearly subscription, a cover needs the yearly one
		if (kind === "cover" ? plan !== "yearly" && plan !== "admin" : !plan) throw new HttpError(403, "Subscription required");
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		user[kind === "avatar" ? "avV" : "cvV"] = Date.now();
		await this.s.put({ ["im:" + kind + ":" + key]: buf, ["u:" + key]: user });
		return this.profile(key, key);
	}

	async imageDelete(key, kind) {
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		user[kind === "avatar" ? "avV" : "cvV"] = 0;
		await this.s.delete("im:" + kind + ":" + key);
		await this.s.put("u:" + key, user);
		return this.profile(key, key);
	}

	async profile(me, key) {
		const user = await this.s.get("u:" + key);
		if (!user) throw new HttpError(404, "No such user");
		return json({
			profile: {
				username: user.name || key,
				display: user.display || null,
				bio: user.bio || null,
				avatarV: user.avV || 0,
				coverV: user.cvV || 0,
				badge: this.badgeOf(key, user),
				followers: user.followers || 0,
				following: user.following || 0,
				isFollowing: !!(await this.s.get(`f:${me}:${key}`)),
				isMe: me === key,
				stats: user.stats || null,
				created: user.created || null,
			},
		});
	}

	async follow(me, key, on) {
		if (me === key) throw new HttpError(400, "You cannot follow yourself");
		const target = await this.s.get("u:" + key);
		if (!target) throw new HttpError(404, "No such user");
		const fk = `f:${me}:${key}`;
		const has = !!(await this.s.get(fk));
		if (on === has) return this.profile(me, key);
		const self = await this.s.get("u:" + me);
		target.followers = Math.max(0, (target.followers || 0) + (on ? 1 : -1));
		self.following = Math.max(0, (self.following || 0) + (on ? 1 : -1));
		if (on) {
			await this.s.put({ [fk]: 1, ["u:" + key]: target, ["u:" + me]: self });
			await this.notify(key, { type: "follow", from: me, fromName: self.display || self.name || me });
		} else {
			await this.s.delete(fk);
			await this.s.put({ ["u:" + key]: target, ["u:" + me]: self });
		}
		return this.profile(me, key);
	}

	async notify(key, n) {
		const t = Date.now();
		await this.s.put(`n:${key}:${pad(t)}${randomHex(2)}`, { ...n, t });
		const all = [...(await this.s.list({ prefix: `n:${key}:` })).keys()];
		if (all.length > 100) await this.s.delete(all.slice(0, all.length - 100).slice(0, 128));
	}

	async notifications(key, after) {
		const list = await this.s.list({ prefix: `n:${key}:`, reverse: true, limit: 50 });
		const items = [...list.values()].filter((n) => n.t > after).sort((a, b) => a.t - b.t);
		return json({ notifications: items });
	}

	convId(a, b) {
		return a < b ? `${a}|${b}` : `${b}|${a}`;
	}

	async conversations(key) {
		const list = await this.s.list({ prefix: `ci:${key}:`, limit: 200 });
		const items = [...list.values()].sort((a, b) => b.last - a.last);
		const users = items.length ? await this.s.get(items.slice(0, 120).map((c) => "u:" + c.other)) : new Map();
		return json({
			conversations: items.map((c) => {
				const u = users.get("u:" + c.other);
				return {
					username: u?.name || c.other,
					display: u?.display || null,
					badge: this.badgeOf(c.other, u),
					last: c.last,
					lastText: c.lastText,
					unread: c.unread || 0,
				};
			}),
		});
	}

	async dmMessages(me, other, after) {
		const id = this.convId(me, other);
		const prefix = `dm:${id}:`;
		const a = Number(after);
		const list = after != null && after !== "" && Number.isFinite(a)
			? await this.s.list({ prefix, start: prefix + pad(a + 1), limit: 100 })
			: await this.s.list({ prefix, reverse: true, limit: 60 });
		const messages = [...list.values()].sort((x, y) => x.seq - y.seq);
		const av = await this.avatarVersions([me, other]);
		const ci = await this.s.get(`ci:${me}:${other}`);
		if (ci && ci.unread) {
			ci.unread = 0;
			await this.s.put(`ci:${me}:${other}`, ci);
		}
		const u = await this.s.get("u:" + other);
		return json({
			messages: messages.map((m) => ({ ...m, av: av[m.u] || 0 })),
			user: u ? { username: u.name || other, display: u.display || null, badge: this.badgeOf(other, u) } : null,
		});
	}

	async dmSend(me, other, { text }) {
		const t = String(text || "").trim();
		if (!t) throw new HttpError(400, "Empty message");
		if (t.length > 2000) throw new HttpError(400, "Message too long");
		if (me === other) throw new HttpError(400, "You cannot message yourself");
		const target = await this.s.get("u:" + other);
		if (!target) throw new HttpError(404, "No such user");
		const rateKey = "r:" + me;
		const last = (await this.s.get(rateKey)) || 0;
		if (Date.now() - last < 700) throw new HttpError(429, "Slow down");
		const id = this.convId(me, other);
		const conv = (await this.s.get("c:" + id)) || { seq: 0 };
		conv.seq += 1;
		const now = Date.now();
		const self = await this.s.get("u:" + me);
		const msg = { seq: conv.seq, u: me, text: t, t: now };
		const mine = (await this.s.get(`ci:${me}:${other}`)) || { other, unread: 0 };
		const theirs = (await this.s.get(`ci:${other}:${me}`)) || { other: me, unread: 0 };
		const preview = t.slice(0, 100);
		Object.assign(mine, { last: now, lastText: preview });
		Object.assign(theirs, { last: now, lastText: preview, unread: (theirs.unread || 0) + 1 });
		await this.s.put({
			[rateKey]: now,
			["c:" + id]: conv,
			[`dm:${id}:${pad(conv.seq)}`]: msg,
			[`ci:${me}:${other}`]: mine,
			[`ci:${other}:${me}`]: theirs,
		});
		await this.notify(other, { type: "dm", from: me, fromName: self.display || self.name || me, text: preview });
		return json({ message: msg });
	}

	// --- community groups: open group chats, listed for everyone ---

	async plan(key) {
		if (key === ADMIN) return "admin";
		const u = await this.s.get("u:" + key);
		return u?.pro && u.pro.until > Date.now() ? u.pro.plan : null;
	}

	groupLimit(plan) {
		if (plan === "admin") return Infinity;
		if (plan === "yearly") return 3;
		if (plan === "monthly") return 2;
		return 1;
	}

	async listGroups(key) {
		const list = await this.s.list({ prefix: "g:", limit: 500 });
		const groups = [...list.values()].sort((a, b) => (b.last || b.created) - (a.last || a.created));
		const plan = await this.plan(key);
		const mine = groups.filter((g) => g.owner === key).length;
		const limit = this.groupLimit(plan);
		return json({
			groups: groups.map((g) => ({ ...g, mine: g.owner === key })),
			canCreate: mine < limit,
			limit: Number.isFinite(limit) ? limit : -1,
			owned: mine,
		});
	}

	async createGroup(key, { name, description }) {
		const title = String(name || "").trim();
		const desc = String(description || "").trim();
		if (title.length < 2 || title.length > 40) throw new HttpError(400, "Group name: 2 to 40 characters");
		if (desc.length > 200) throw new HttpError(400, "Description: at most 200 characters");
		const plan = await this.plan(key);
		const list = await this.s.list({ prefix: "g:", limit: 500 });
		const mine = [...list.values()].filter((g) => g.owner === key).length;
		if (mine >= this.groupLimit(plan)) throw new HttpError(403, "You reached your group limit");
		const user = await this.s.get("u:" + key);
		const id = Date.now().toString(36) + randomHex(3);
		const group = { id, name: title, description: desc, owner: key, ownerName: user?.name || key, created: Date.now(), last: Date.now(), seq: 0, count: 0 };
		await this.s.put("g:" + id, group);
		return json({ group: { ...group, mine: true } });
	}

	async deleteGroup(key, gid) {
		const g = await this.s.get("g:" + gid);
		if (!g) throw new HttpError(404, "No such group");
		if (g.owner !== key && key !== ADMIN) throw new HttpError(403, "Only the owner can delete it");
		await this.s.delete("g:" + gid);
		for (;;) {
			const keys = [...(await this.s.list({ prefix: `m:${gid}:`, limit: 128 })).keys()];
			if (keys.length === 0) break;
			await this.s.delete(keys);
		}
		return json({ ok: true });
	}

	async getMessages(gid, after) {
		const g = await this.s.get("g:" + gid);
		if (!g) throw new HttpError(404, "No such group");
		const prefix = `m:${gid}:`;
		let list;
		const a = Number(after);
		if (after != null && after !== "" && Number.isFinite(a)) {
			list = await this.s.list({ prefix, start: prefix + pad(a + 1), limit: 100 });
		} else {
			list = await this.s.list({ prefix, reverse: true, limit: 60 });
		}
		const messages = [...list.values()].sort((x, y) => x.seq - y.seq);
		const av = await this.avatarVersions(messages.map((m) => m.u));
		return json({ group: g, messages: messages.map((m) => ({ ...m, av: av[m.u] || 0 })) });
	}

	async avatarVersions(keys) {
		const uniq = [...new Set(keys.filter(Boolean))].slice(0, 120);
		const out = {};
		if (!uniq.length) return out;
		const users = await this.s.get(uniq.map((k) => "u:" + k));
		for (const k of uniq) out[k] = users.get("u:" + k)?.avV || 0;
		return out;
	}

	async postMessage(key, gid, { text }) {
		const t = String(text || "").trim();
		if (!t) throw new HttpError(400, "Empty message");
		if (t.length > 1000) throw new HttpError(400, "Message too long");
		const g = await this.s.get("g:" + gid);
		if (!g) throw new HttpError(404, "No such group");
		const rateKey = "r:" + key;
		const last = (await this.s.get(rateKey)) || 0;
		if (Date.now() - last < 1000) throw new HttpError(429, "Slow down");
		await this.s.put(rateKey, Date.now());
		const user = await this.s.get("u:" + key);
		g.seq = (g.seq || 0) + 1;
		g.count = (g.count || 0) + 1;
		g.last = Date.now();
		const msg = { seq: g.seq, u: key, name: user?.name || key, badge: await this.plan(key), text: t, t: g.last };
		await this.s.put({ ["g:" + gid]: g, [`m:${gid}:${pad(g.seq)}`]: msg });
		return json({ message: msg });
	}

	async deleteMessage(key, gid, seq) {
		const g = await this.s.get("g:" + gid);
		if (!g) throw new HttpError(404, "No such group");
		const mk = `m:${gid}:${pad(seq)}`;
		const msg = await this.s.get(mk);
		if (!msg) return json({ ok: true });
		if (msg.u !== key && g.owner !== key && key !== ADMIN) throw new HttpError(403, "Not allowed");
		await this.s.delete(mk);
		return json({ ok: true });
	}

	// --- AI assistant for manga and manhwa; the key never leaves the server ---

	async ai(key, { messages }) {
		const apiKey = this.env.AI_KEY || "";
		if (!apiKey) throw new HttpError(503, "Assistant is not available");
		if (!Array.isArray(messages) || messages.length === 0) throw new HttpError(400, "Nothing to answer");
		const plan = await this.plan(key);
		const day = new Date().toISOString().slice(0, 10);
		const qKey = `q:${key}:${day}`;
		const used = (await this.s.get(qKey)) || 0;
		const limit = plan ? 300 : 30;
		if (used >= limit) throw new HttpError(429, "Daily limit reached, try again tomorrow");
		const contents = messages.slice(-20).map((x) => ({
			role: x.role === "model" ? "model" : "user",
			parts: [{ text: String(x.text || "").slice(0, 4000) }],
		}));
		const payload = {
			systemInstruction: { parts: [{ text: AI_PROMPT }] },
			contents,
			generationConfig: { temperature: 0.7, maxOutputTokens: 4096 },
		};
		const models = [AI_MODEL, "gemini-flash-latest", "gemini-flash-lite-latest", "gemini-3.8-flash-lite", "gemini-2.5-flash", "gemini-2.5-flash-lite"];
		let lastError = "";
		const started = Date.now();
		for (let pass = 0; pass < 2; pass++) {
			for (const model of models) {
				if (Date.now() - started > 80000) break;
				const url = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(apiKey)}`;
				let r;
				try {
					r = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload), signal: AbortSignal.timeout(30000) });
				} catch (e) {
					lastError += ` | ${model} timeout`;
					continue;
				}
				const data = await r.json().catch(() => null);
				if (r.ok && data) {
					const text = (data.candidates?.[0]?.content?.parts || []).filter((p) => !p.thought).map((p) => p.text || "").join("").trim();
					if (text) {
						await this.s.put(qKey, used + 1);
						return json({ text, left: limit - used - 1 });
					}
					lastError += ` | ${model} empty ${data.candidates?.[0]?.finishReason || ""}`;
				} else {
					lastError += ` | ${model} ${r.status} ${(data?.error?.message || "").slice(0, 80)}`;
				}
			}
			await new Promise((res) => setTimeout(res, 1500));
		}
		throw new HttpError(502, "Assistant error: " + lastError.slice(0, 600));
	}

	// --- the assistant on the Discord server: one question at a time, 20 a day for each Discord user ---

	async discordAsk({ uid, question }) {
		const apiKey = this.env.AI_KEY || "";
		if (!apiKey) throw new HttpError(503, "المساعد غير متاح حالياً");
		const text = String(question || "").trim().slice(0, 1500);
		if (!text) throw new HttpError(400, "اكتب سؤالك");
		const day = new Date().toISOString().slice(0, 10);
		const qKey = `dq:${String(uid).slice(0, 30)}:${day}`;
		const used = (await this.s.get(qKey)) || 0;
		if (used >= 20) throw new HttpError(429, "وصلت للحد اليومي (20 سؤال). جرّب بكرة.");
		const payload = {
			systemInstruction: { parts: [{ text: AI_PROMPT + " You are answering inside the Koma Discord server: keep the answer under 1500 characters and do not use tables." }] },
			contents: [{ role: "user", parts: [{ text }] }],
			generationConfig: { temperature: 0.7, maxOutputTokens: 2048 },
		};
		const models = ["gemini-flash-lite-latest", "gemini-2.5-flash-lite", "gemini-flash-latest"];
		const started = Date.now();
		for (const model of models) {
			if (Date.now() - started > 22000) break;
			const url = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(apiKey)}`;
			let r;
			try {
				r = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload), signal: AbortSignal.timeout(9000) });
			} catch (e) {
				continue;
			}
			const data = await r.json().catch(() => null);
			if (r.ok && data) {
				const out = (data.candidates?.[0]?.content?.parts || []).filter((x) => !x.thought).map((x) => x.text || "").join("").trim();
				if (out) {
					await this.s.put(qKey, used + 1);
					return json({ text: out, left: 20 - used - 1 });
				}
			}
		}
		throw new HttpError(502, "المساعد مشغول حالياً، جرّب بعد شوية.");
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

const AI_MODEL = "gemini-3.8-flash";
const AI_PROMPT =
	"You are Koma Assistant, the helper inside the Koma manga reader app. You help with manga, manhwa, manhua and webtoons: " +
	"recommendations based on taste, summaries without spoilers unless asked, characters, genres, reading order, similar titles, " +
	"and how to use the app. Answer in the language the user writes in; Arabic users often write in Egyptian Arabic, so reply " +
	"naturally in Arabic. Keep answers clear and reasonably short. Never produce sexual or adult content, and do not recommend " +
	"hentai or adult titles. If unsure about a fact, say so.";

function pad(n) {
	return String(n).padStart(12, "0");
}

// Storage keys are read in ascending order, so time is written backwards: newest first.
function invTime(ts) {
	return String(Math.max(0, 9999999999999 - Math.floor(Number(ts) || 0))).padStart(13, "0");
}

// The id kone already uses for a work: sha1 of the lowercased title with everything but letters and digits dropped.
// Koma sends only a title, so the server makes the same id from it.
async function historyWorkId(workId, title) {
	const id = String(workId || "").trim();
	if (id) {
		if (!/^w[0-9a-f]{8,40}$/.test(id)) throw new HttpError(400, "Bad work id");
		return id;
	}
	const name = String(title || "").trim();
	if (!name) throw new HttpError(400, "Send a title or a work id");
	const normalized = name.toLowerCase().replace(/[^\p{L}\p{N}]/gu, "") || name;
	const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(normalized));
	const hex = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
	return "w" + hex.slice(0, 16);
}

// One history record, from whatever the client could send. Everything about the chapter is optional.
async function historyRecord(payload, pathWork) {
	if (!payload || typeof payload !== "object") throw new HttpError(400, "Bad request");
	const title = clip(payload.title ?? payload.manga?.title, 300);
	const chapter = payload.chapter && typeof payload.chapter === "object" ? payload.chapter : {};
	const page = intOrNull(payload.page);
	const pages = intOrNull(payload.pages ?? payload.total_pages);
	let percent = Number(payload.percent);
	percent = Number.isFinite(percent) ? Math.round(Math.min(1, Math.max(0, percent)) * 10000) / 10000 : null;
	if (percent == null && page != null && pages) percent = Math.round((page / pages) * 10000) / 10000;
	const at = Number(payload.updated_at ?? payload.updatedAt);
	const now = Date.now();
	return {
		work_id: await historyWorkId(pathWork || payload.work_id || payload.workId, title),
		title: title || null,
		source: clip(payload.source, 64),
		source_id: clip(payload.source_id ?? payload.sourceId, 512),
		chapter: {
			id: clip(chapter.id ?? payload.chapter_id, 64),
			name: clip(chapter.name ?? payload.chapter_name, 200),
			number: clip(chapter.number ?? payload.chapter_number, 32),
			url: clip(chapter.url ?? payload.chapter_url, 2048),
		},
		page,
		pages,
		percent,
		read: payload.read === undefined ? true : !!payload.read,
		updated_at: Number.isFinite(at) && at > 0 ? Math.min(Math.floor(at), now) : now,
	};
}

function clip(v, max) {
	if (v == null) return null;
	const s = String(v).trim();
	return s ? s.slice(0, max) : null;
}

function intOrNull(v) {
	const n = Number(v);
	if (!Number.isFinite(n) || n < 0) return null;
	return Math.min(1000000, Math.floor(n));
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
