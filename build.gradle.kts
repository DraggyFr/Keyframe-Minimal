plugins {
    id("org.polyfrost.mod")
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
}

val isOrnithe = sc.current.version == "1.8.9"

polyfrost {
    if (sc.current.version != "1.21.4") oneconfig()
    classTweaker = "keyframe.accesswidener"
    lint {
        javaWarningsAsErrors = false
        kotlinWarningsAsErrors = false
    }
    modJson {
        onlyOn("fabric") {
            if (!isOrnithe) depends("fabric-api", ">=${polyfrost.prop("deps.fabric_api")}")
            entrypoint("voicechat", "org.polyfrost.keyframe.recording.SimpleVoiceChat")
        }
    }
}

// The MixinSquared dependency is resolved by the generated version subprojects,
// not by the root project. Keep its repository declaration in that same scope and
// make the documented mirrors exclusive so Gradle never selects the failing origin.
subprojects {
    if (name == "1.21.4-fabric") {
        repositories {
            exclusiveContent {
                forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth1214" } }
                filter { includeGroup("maven.modrinth") }
            }
            exclusiveContent {
                forRepository { maven("https://redirector.kotlinlang.org/maven/compose-dev") { name = "KotlinComposeDev1214" } }
                filter { includeGroupAndSubgroups("org.jetbrains") }
            }
        }
    }
    repositories {
        exclusiveContent {
            forRepositories(
                maven("https://repo.polyfrost.cc/releases") { name = "PolyfrostMixinSquaredMirror" },
                maven("https://maven.enjarai.dev/mirrors") { name = "MixinSquaredMirror" }
            )
            filter { includeGroup("com.github.bawnorton.mixinsquared") }
        }
    }
}

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.maxhenkel.de/repository/public") { name = "MaxHenkel" } }
        filter { includeGroup("de.maxhenkel.voicechat") }
    }
}

dependencies {
    if (sc.current.version == "1.21.4") {
        // OneConfig 1.9.4 supplies the Minecraft 1.21.4 runtime. Its public API
        // modules use the separate 1.6.2+post.1 version line.
        modImplementation("maven.modrinth:AibBIVmj:8IRItELn")
        modImplementation("maven.modrinth:eHe8QhtD:FW6i6Jmt")

        listOf("commands", "config", "config-impl", "events", "hud", "internal",
            "notifications", "ui", "utils")
            .forEach { module ->
                implementation("org.polyfrost.oneconfig:$module:${polyfrost.prop("deps.oneconfig_api")}")
            }

        // This API module has its own published version suffix.
        implementation("org.polyfrost.oneconfig:poly-compose:1.6.2-1")
        modCompileOnly("org.polyfrost.oneconfig:compose-bundle:2.1.0+compose.1.13.0-alpha02")
    }

    if (isOrnithe) {
        modCompileOnly("maven.modrinth:argentum:${polyfrost.prop("deps.argentum")}")
        compileOnly("org.embeddedt.celeritas:celeritas-common:${polyfrost.prop("deps.celeritas")}") { isTransitive = false }
    } else {
        compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.20")
    }

    if (sc.current.parsed >= "1.21.11") modCompileOnly("maven.modrinth:better-screens:${polyfrost.prop("deps.better_screens")}")
    if (sc.current.parsed >= "1.21.11") modCompileOnly("maven.modrinth:yacl:${polyfrost.prop("deps.yacl")}")

    implementation(include("io.github.jaredmdobson:concentus:1.0.2")!!)
    compileOnly("org.jspecify:jspecify:1.0.0")

    testImplementation(kotlin("test"))
    testCompileOnly(kotlin("test-junit5"))
}
