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
        // OneConfig's 1.21.4 runtime distribution is published on Modrinth.
        // Its internal module exposes the Config, HUD, UI, Compose and notification APIs
        // that Keyframe compiles against; its POM pulls in the dependent modules.
        modImplementation("maven.modrinth:AibBIVmj:8IRItELn")
        implementation("org.polyfrost.oneconfig:internal:${polyfrost.prop("deps.oneconfig")}")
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
