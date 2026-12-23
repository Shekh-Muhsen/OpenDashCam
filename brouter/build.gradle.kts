plugins { `java-library` }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-nowarn"); options.encoding = "UTF-8" }
dependencies { testImplementation(libs.junit) }
tasks.test { testLogging.showStandardStreams = true; inputs.property("data", providers.environmentVariable("ROUTE_DATA").orElse("")) }
