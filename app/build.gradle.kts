plugins {
    id("com.android.application") version "8.9.1"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}

val galleryVersion = providers.fileContents(rootProject.layout.projectDirectory.file("VERSION")).asText.get().trim()
require(Regex("""0\.1\.(0|[1-9][0-9]{0,2})""").matches(galleryVersion)) {
    "VERSION must be 0.1.PATCH with a patch from 0 to 999"
}

android {
    namespace = "com.pixelkarma.pkgallery"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.pixelkarma.pkgallery"
        minSdk = 29
        targetSdk = 35
        versionCode = 1000 + galleryVersion.substringAfterLast('.').toInt()
        versionName = galleryVersion
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

val bundleIcon by tasks.registering(Sync::class) {
    from(rootProject.file("artwork/appicon.png")) { into("drawable-nodpi") }
    into(layout.buildDirectory.dir("generated/artwork"))
}
android.sourceSets["main"].res.srcDir(bundleIcon.map { it.destinationDir })
tasks.named("preBuild") { dependsOn(bundleIcon) }

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.foundation:foundation:1.8.2")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.material:material-icons-core:1.6.0")
    testImplementation("junit:junit:4.13.2")
}
