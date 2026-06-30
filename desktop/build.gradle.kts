import org.gradle.jvm.tasks.Jar
import org.gradle.api.tasks.Exec

plugins {
    kotlin("jvm") version "1.9.24"
    id("org.jetbrains.compose") version "1.6.11"
}

group = "com.meetingarchive"
version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
}

tasks.named<Jar>("jar") {
    archiveClassifier.set("all")
    manifest {
        attributes["Main-Class"] = "com.meetingarchive.desktop.MainKt"
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    )
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

tasks.register<Copy>("copyRunnableJar") {
    dependsOn(tasks.named("jar"))
    from(tasks.named<Jar>("jar"))
    into(layout.buildDirectory.dir("libs"))
    rename { "MeetingArchiveRecorder.jar" }
}

tasks.register<Exec>("publishNativeAudioHelper") {
    workingDir(rootProject.projectDir)
    commandLine(
        "dotnet",
        "publish",
        "native-audio-helper/NativeAudioHelper.csproj",
        "-c",
        "Release",
        "-r",
        "win-x64",
        "--self-contained",
        "false",
        "-p:UseAppHost=false",
        "-o",
        layout.buildDirectory.dir("native-audio-helper").get().asFile.absolutePath
    )
}

tasks.named("copyRunnableJar") {
    dependsOn(tasks.named("publishNativeAudioHelper"))
}

compose.desktop {
    application {
        mainClass = "com.meetingarchive.desktop.MainKt"
        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe)
            packageName = "MeetingArchiveRecorder"
            packageVersion = "0.1.0"
            windows {
                shortcut = true
                menu = true
                dirChooser = true
                perUserInstall = true
            }
        }
    }
}
