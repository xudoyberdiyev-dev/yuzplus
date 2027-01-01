plugins {
    java
    id("org.springframework.boot") version "4.1.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "uz.yuzplus"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

extra["springModulithVersion"] = "2.1.1"
val springdocVersion = "3.0.2"

dependencyManagement {
    imports {
        mavenBom("org.springframework.modulith:spring-modulith-bom:${property("springModulithVersion")}")
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:$springdocVersion")
    implementation("org.apache.poi:poi-ooxml:5.4.1")
    // Chop etish shakllari: Thymeleaf shablon → OpenHTMLtoPDF (SPEC 10). Shrift — DejaVu Sans (lotin/kirill, ʻ ʼ).
    implementation("org.thymeleaf:thymeleaf")
    implementation("io.github.openhtmltopdf:openhtmltopdf-pdfbox:1.1.22")
    implementation("org.postgresql:postgresql") // LISTEN/NOTIFY (notification.LiveSignalListener)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all", "-Werror", "-Xlint:-processing", "-Xlint:-serial"))
}

tasks.withType<Test> {
    useJUnitPlatform()
    systemProperty("user.timezone", "Asia/Tashkent")
    // 21.12: kontekstlar koʻpayib CI’da OutOfMemoryError (ApiDocsDisabledIT) — kesh chegarasi (LRU yopadi) va aniq heap
    systemProperty("spring.test.context.cache.maxSize", "12")
    maxHeapSize = "4g"
    // Testlarda xodim chegarasi oʻchiq (koʻp IT xodim yaratadi); chegara EmployeeLimitIT da alohida tekshiriladi
    systemProperty("yuzplus.employees.limit", "0")
    // SetupIT boʻsh bazani kutadi (kompaniya yoʻq) — @Order bilan birinchi ishlaydi; qolganlari topilish tartibida
    systemProperty("junit.jupiter.testclass.order.default", "org.junit.jupiter.api.ClassOrderer\$OrderAnnotation")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// 26.12: CI’da testlar parallel job’larga boʻlinadi (-PshardCount=N -PshardIndex=0..N−1) — 25 daqiqa chegarasi.
// N CI’da ci.yml dagi `matrix.shard` roʻyxatidan (strategy.job-total) keladi; 01.01.2027 dan N=3.
// Har yuqori darajadagi klass (ichki/@Nested klasslari bilan) aniq bitta shard’ga tushadi (quyidagi `shardOf`):
//   N == 2: qoʻlda biriktirilgan (`pinned`) yoki nom xeshi mod 2;
//   N >= 3: AvgSalesIT va `pinned` dagi uzoq IT’lar → oxirgi shard (N−1), qolganlari nom xeshi mod (N−1) → 0..N−2.
// OpenAPI tavsifini yozadigan IT doim 0-shard’da («OpenAPI frontend bilan mosmi» qadami shu job’da).
// Taqsimot rejasi build/test-shard-plan.txt ga yoziladi — CI agregat job’i toʻliqlik/takrorlanmaslikni tekshiradi.
val testShardCount = (findProperty("shardCount") as String?)?.toInt() ?: 1
val testShardIndex = (findProperty("shardIndex") as String?)?.toInt() ?: 0
require(testShardCount >= 1 && testShardIndex in 0 until testShardCount) {
    "shardIndex $testShardIndex shardCount $testShardCount oraligʻida emas"
}
if (testShardCount > 1) {
    tasks.named<Test>("test") {
        val count = testShardCount
        val index = testShardIndex
        // Qoʻlda biriktirilgan klasslar — shard soniga qarab uch xil roʻyxat (N oʻzgarsa oʻlchab qayta koʻring).
        // count == 2 (26.12 dagi eski sxema, hozir CI’da ishlatilmaydi): OpenAPI IT → 0; eng uzoq AvgSalesIT (~9 daq) → 1,
        // uning oʻrniga 1-shard’ning uzoq Platform*IT lari → 0 (26.12 oʻlchovi: 18,2 / 7,6 daq edi).
        val pinned = if (count == 2) {
            mapOf(
                "uz.yuzplus.shared.web.OpenApiSpecExportIT" to 0,
                "uz.yuzplus.reporting.avgsales.AvgSalesIT" to 1,
                "uz.yuzplus.identity.company.PlatformBillingIT" to 0,
                "uz.yuzplus.identity.company.PlatformSupportIT" to 0,
                "uz.yuzplus.identity.company.PlatformMessageLogIT" to 0,
            )
        } else if (count >= 3) {
            // count >= 3 (hozirgi CI, N=3). 01.01.2027 oʻlchovi (3 shard, faqat AvgSalesIT oxirgisida): 739 / 440 / 124 s
            // klass vaqti (16,8 / 11,1 / 3,6 daq) — 0-shard’ning eng uzoq 3 klassi (~300 s) oxirgi shard’ga.
            // AvgSalesIT bu roʻyxatda emas — u pastdagi `dedicated` orqali oxirgi shard’ga tushadi.
            mapOf(
                "uz.yuzplus.shared.web.OpenApiSpecExportIT" to 0,
                "uz.yuzplus.identity.company.SupportAccessIT" to count - 1,
                "uz.yuzplus.identity.company.PlatformStaffIT" to count - 1,
                "uz.yuzplus.integration.opening.MigrationApplyIT" to count - 1,
            )
        } else {
            // count == 1 bu blokka kirmaydi (shardCount > 1); bu tarmoq amalda ishlatilmaydi — himoya uchun
            mapOf("uz.yuzplus.shared.web.OpenApiSpecExportIT" to 0)
        }
        // 01.01.2027: 2 shard’da 1-shard ~20 daq (AvgSalesIT ~9 daq) edi — count >= 3 da AvgSalesIT (+ `pinned`) oxirgi
        // shard’da, qolganlari nom xeshi mod (count − 1) boʻyicha 0..count−2 ga. count == 2 da `pinned` yoki xesh mod 2.
        val dedicated = "uz.yuzplus.reporting.avgsales.AvgSalesIT"
        val shardOf = { className: String ->
            when {
                count >= 3 && className == dedicated -> count - 1
                count >= 3 -> pinned[className] ?: Math.floorMod(className.hashCode(), count - 1)
                else -> pinned[className] ?: Math.floorMod(className.hashCode(), count)
            }
        }
        val topLevel = { relativePath: String ->
            relativePath.removeSuffix(".class").substringBefore('$').replace('/', '.')
        }
        inputs.property("shardCount", count)
        inputs.property("shardIndex", index)
        exclude(
            Spec<FileTreeElement> { el ->
                !el.isDirectory && el.name.endsWith(".class") && shardOf(topLevel(el.relativePath.pathString)) != index
            },
        )
        val planFile = layout.buildDirectory.file("test-shard-plan.txt").get().asFile
        val classDirs = testClassesDirs
        doFirst {
            val plan = sortedSetOf<String>()
            classDirs.asFileTree.visit {
                if (!isDirectory && name.endsWith(".class")) {
                    val cls = topLevel(relativePath.pathString)
                    plan.add("$cls ${shardOf(cls)}")
                }
            }
            planFile.parentFile.mkdirs()
            planFile.writeText(plan.joinToString("\n", postfix = "\n"))
        }
    }
}
