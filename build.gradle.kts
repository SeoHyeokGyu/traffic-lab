// 공통 서비스 설정은 buildSrc 의 traffic-lab.spring-service 플러그인에 있다. 각 모듈이 직접 적용한다.
plugins {
    alias(libs.plugins.spotless)
}

repositories {
    mavenCentral()
}

spotless {
    java {
        target("platform/*/src/**/*.java", "scenarios/**/src/**/*.java")
        targetExclude("**/build/**")
        googleJavaFormat(libs.versions.google.java.format.get())
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

val jacocoToolVersion = libs.versions.jacoco.get()

subprojects {
    if (path == ":platform:scenario-contract") {
        return@subprojects
    }
    pluginManager.withPlugin("java") {
        apply(plugin = "jacoco")
        extensions.configure<JacocoPluginExtension> {
            toolVersion = jacocoToolVersion
        }
        tasks.withType<JacocoReport>().configureEach {
            dependsOn(tasks.named("test"))
            reports {
                xml.required.set(true)
                html.required.set(true)
            }
        }
    }
}
