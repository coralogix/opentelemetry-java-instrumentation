val stableVersion = "2.33.1-cx-SNAPSHOT"
val alphaVersion = "2.33.1-cx-alpha-SNAPSHOT"

val apidiffBaselineVersion = "2.32.0"

allprojects {
  if (findProperty("otel.stable") != "true") {
    version = alphaVersion
  } else {
    version = stableVersion
  }
  extra["apidiffBaselineVersion"] = apidiffBaselineVersion
}
