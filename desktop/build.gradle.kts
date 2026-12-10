import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
	kotlin("jvm") version "2.2.10"
	kotlin("plugin.compose") version "2.2.10"
	kotlin("plugin.serialization") version "2.2.10"
	id("org.jetbrains.compose") version "1.9.0"
}

val appVersion = (findProperty("appVersion") as String?) ?: "1.0.0"

kotlin {
	jvmToolchain(21)
}

dependencies {
	implementation(compose.desktop.currentOs)
	implementation(compose.material3)
	implementation(compose.materialIconsExtended)
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
	implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
	implementation("com.squareup.okhttp3:okhttp:5.4.0")
	implementation("org.jsoup:jsoup:1.21.2")
	implementation("org.json:json:20240303")
	implementation("com.github.clquwu:kotatsu-parsers-redo:3432a85ac0")
}

compose.desktop {
	application {
		mainClass = "koma.desktop.MainKt"
		nativeDistributions {
			targetFormats(TargetFormat.Exe, TargetFormat.Msi)
			packageName = "Koma"
			packageVersion = appVersion
			description = "Koma manga reader"
			vendor = "Koma"
			modules("java.sql", "java.naming", "jdk.unsupported", "java.net.http", "jdk.crypto.ec")
			windows {
				menuGroup = "Koma"
				shortcut = true
				dirChooser = true
				perUserInstall = true
				upgradeUuid = "5b0f6a5e-3c1a-4d7e-9a43-6f3c0a6b2d11"
			}
		}
		buildTypes.release.proguard {
			isEnabled.set(false)
		}
	}
}
