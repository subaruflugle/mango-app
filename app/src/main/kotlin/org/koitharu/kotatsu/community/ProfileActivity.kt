package org.koitharu.kotatsu.community

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.target
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.account.ui.MangoLoginActivity
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoProfileBinding
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/** Mango: someone's account (or your own): name with the verified mark, username, bio, reading progress. */
@AndroidEntryPoint
class ProfileActivity : BaseActivity<ActivityMangoProfileBinding>() {

	@Inject
	lateinit var account: MangoAccount

	@Inject
	lateinit var coil: ImageLoader

	/** Which picture the gallery is picking: "avatar" or "cover". */
	private var pendingKind = "avatar"

	private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
		if (uri != null) uploadPicked(pendingKind, uri)
	}

	private var username: String? = null
	private var profile: MangoAccount.Profile? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoProfileBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_profile)
		if (!account.isSignedIn) {
			Toast.makeText(this, R.string.mango_social_sign_in, Toast.LENGTH_LONG).show()
			startActivity(Intent(this, MangoLoginActivity::class.java))
			finish()
			return
		}
		viewBinding.buttonMessage.setOnClickListener {
			profile?.let { startActivity(DmChatActivity.intent(this, it.username, it.shownName)) }
		}
		viewBinding.buttonPrimary.setOnClickListener { onPrimaryClick() }
		val byName = intent.getStringExtra(EXTRA_DISPLAY)
		if (byName != null) {
			resolve(byName)
			return
		}
		username = intent.getStringExtra(EXTRA_USERNAME) ?: account.username
		if (username == null) {
			finish()
			return
		}
		load()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.scrollView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private fun resolve(display: String) {
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			val found = runCatching { account.whois(display) }.getOrNull()
			if (found == null) {
				toast(getString(R.string.mango_profile_not_found))
				finish()
				return@launch
			}
			username = found
			load()
		}
	}

	private fun load() {
		val name = username ?: return
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			try {
				show(account.profile(name))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private fun show(p: MangoAccount.Profile) {
		profile = p
		val b = viewBinding
		b.content.visibility = View.VISIBLE
		b.textViewAvatar.text = p.shownName.trim().take(1).uppercase()
		val avatarUrl = p.avatarUrl
		b.imageViewAvatar.isVisible = avatarUrl != null
		if (avatarUrl != null) {
			coil.enqueue(ImageRequest.Builder(this).data(avatarUrl).target(b.imageViewAvatar).build())
		}
		val coverUrl = p.coverUrl
		b.imageViewCover.isVisible = coverUrl != null
		if (coverUrl != null) {
			coil.enqueue(ImageRequest.Builder(this).data(coverUrl).target(b.imageViewCover).build())
		}
		MangoBadgeColors.of(p.badge)?.let { b.textViewAvatar.setTextColor(it) }
		b.textViewName.text = p.shownName
		MangoBadgeColors.setVerified(b.textViewName, p.badge)
		b.textViewUsername.text = "@" + p.username
		b.textViewBio.isVisible = !p.bio.isNullOrBlank() || p.isMe
		b.textViewBio.text = p.bio ?: getString(R.string.mango_profile_no_bio)
		b.textViewFollow.text = getString(R.string.mango_profile_follow_counts, p.followers, p.following)
		b.buttonMessage.isVisible = !p.isMe
		when {
			p.isMe -> {
				b.buttonPrimary.setText(R.string.mango_profile_edit)
				b.buttonPrimary.setIconResource(R.drawable.ic_edit)
			}

			p.isFollowing -> {
				b.buttonPrimary.setText(R.string.mango_profile_unfollow)
				b.buttonPrimary.icon = null
			}

			else -> {
				b.buttonPrimary.setText(R.string.mango_profile_follow)
				b.buttonPrimary.setIconResource(R.drawable.ic_add)
			}
		}
		b.textViewStats.text = buildString {
			val st = p.stats
			if (st == null) {
				append(getString(R.string.mango_profile_no_stats))
			} else {
				append(getString(R.string.mango_profile_stats, st.manga, st.chapters, st.favourites))
				if (st.recent.isNotEmpty()) {
					append("\n\n").append(getString(R.string.mango_profile_recent)).append('\n')
					st.recent.forEach { append("• ").append(it).append('\n') }
				}
			}
			if (p.created > 0) {
				append("\n").append(
					getString(R.string.mango_profile_joined, DateFormat.getDateInstance().format(Date(p.created))),
				)
			}
		}.trim()
	}

	private fun removePicture(kind: String) {
		lifecycleScope.launch {
			try {
				show(account.deleteImage(kind))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			}
		}
	}

	private fun uploadPicked(kind: String, uri: Uri) {
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			try {
				val bytes = withContext(Dispatchers.Default) { encode(uri, kind) }
				if (bytes == null) {
					toast(getString(R.string.koma_photo_failed))
				} else {
					show(account.uploadImage(kind, bytes))
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	/** Crops the picture to a square (profile picture) or a wide strip (cover) and squeezes it under the server's limit. */
	private fun encode(uri: Uri, kind: String): ByteArray? {
		val wantedWidth = if (kind == "avatar") 384 else 960
		val wantedHeight = if (kind == "avatar") 384 else 480
		val source = decode(uri, wantedWidth * 2) ?: return null
		val ratio = wantedWidth.toFloat() / wantedHeight
		var w = source.width
		var h = (w / ratio).toInt()
		if (h > source.height) {
			h = source.height
			w = (h * ratio).toInt()
		}
		val cropped = Bitmap.createBitmap(source, (source.width - w) / 2, (source.height - h) / 2, w, h)
		val scaled = Bitmap.createScaledBitmap(cropped, wantedWidth, wantedHeight, true)
		var quality = 88
		while (quality >= 40) {
			val out = ByteArrayOutputStream()
			scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
			if (out.size() <= 110_000) return out.toByteArray()
			quality -= 8
		}
		return null
	}

	private fun decode(uri: Uri, maxSide: Int): Bitmap? = runCatching {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
				decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
				val big = maxOf(info.size.width, info.size.height)
				if (big > maxSide) decoder.setTargetSampleSize(big / maxSide)
			}
		} else {
			val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
			contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
			var sample = 1
			while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
			contentResolver.openInputStream(uri)?.use {
				BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
			}
		}
	}.getOrNull()

	private fun onPrimaryClick() {
		val p = profile ?: return
		if (p.isMe) {
			editProfile(p)
			return
		}
		viewBinding.buttonPrimary.isEnabled = false
		lifecycleScope.launch {
			try {
				show(account.follow(p.username, !p.isFollowing))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message)
			} finally {
				viewBinding.buttonPrimary.isEnabled = true
			}
		}
	}

	private fun editProfile(p: MangoAccount.Profile) {
		val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
		val nameLayout = TextInputLayout(this).apply { hint = getString(R.string.mango_profile_display_name) }
		val nameEdit = TextInputEditText(nameLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
			maxLines = 1
			setText(p.display.orEmpty())
		}
		nameLayout.addView(nameEdit)
		val bioLayout = TextInputLayout(this).apply { hint = getString(R.string.mango_profile_bio) }
		val bioEdit = TextInputEditText(bioLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			maxLines = 5
			setText(p.bio.orEmpty())
		}
		bioLayout.addView(bioEdit)
		fun action(textRes: Int, onClick: () -> Unit) = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
			setText(textRes)
			isAllCaps = false
			gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
			setOnClickListener { onClick() }
		}
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad, pad / 2, pad, 0)
			addView(nameLayout)
			addView(bioLayout)
			addView(action(R.string.koma_photo_change) { pickFor("avatar") })
			if (p.avatarV > 0) addView(action(R.string.koma_photo_remove) { removePicture("avatar") })
			addView(action(R.string.koma_cover_change) { pickFor("cover") })
			if (p.coverV > 0) addView(action(R.string.koma_cover_remove) { removePicture("cover") })
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.mango_profile_edit)
			.setView(box)
			.setPositiveButton(R.string.save) { _, _ ->
				lifecycleScope.launch {
					try {
						show(
							account.editProfile(
								nameEdit.text?.toString().orEmpty().trim(),
								bioEdit.text?.toString().orEmpty().trim(),
							),
						)
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						toast(e.message)
					}
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	/** A profile picture needs a monthly or yearly subscription, a cover the yearly one. */
	private fun pickFor(kind: String) {
		val u = account.user
		val active = u != null && (u.isAdmin || (u.isPro && (u.proUntil ?: 0L) > System.currentTimeMillis()))
		val allowed = if (kind == "cover") u != null && (u.isAdmin || (active && u.proPlan == "yearly")) else active
		if (allowed) {
			pendingKind = kind
			pickImage.launch("image/*")
			return
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.koma_pro_only_title)
			.setMessage(if (kind == "cover") R.string.koma_pro_only_cover else R.string.koma_pro_only_avatar)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.koma_pro_see_plans) { _, _ ->
				startActivity(Intent(this, org.koitharu.kotatsu.account.ui.MangoProActivity::class.java))
			}
			.show()
	}

	private fun toast(text: String?) {
		Toast.makeText(this, text ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
	}

	companion object {

		private const val EXTRA_USERNAME = "username"
		private const val EXTRA_DISPLAY = "display"

		/** Opens the account behind a name shown under comments. */
		fun byName(context: Context, display: String) =
			Intent(context, ProfileActivity::class.java).putExtra(EXTRA_DISPLAY, display)

		fun intent(context: Context, username: String?) =
			Intent(context, ProfileActivity::class.java).putExtra(EXTRA_USERNAME, username)
	}
}
