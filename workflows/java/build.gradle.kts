plugins {
    java
    application
}

application {
    mainClass.set("banking.BankingWorker")
    applicationName = "worker"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("io.temporal:temporal-sdk:1.40.0")
    implementation("io.temporal:temporal-envconfig:1.40.0")
    implementation("org.slf4j:slf4j-simple:2.0.17")

    testImplementation("io.temporal:temporal-testing:1.40.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.junit.jupiter:junit-jupiter-params")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}
