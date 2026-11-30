# Third-party components

The [Apache License 2.0](LICENSE) covers AutoVideo Public's original code. The components below are subject to their own terms.

## Unofficial legacy Android Auto SDK

The car screen uses the `com.google.android.apps.auto.sdk` interfaces of an unofficial legacy projection bridge. A compatible AAR is required at build time. The expected local path is `app/libs/aauto.aar`; set `-PautoVideoProjectionAar=<absolute path>` to use an authorized copy outside the checkout.

The AAR used for compatibility testing had SHA-256 `99337c3b591ac9670c12b508da38886aedba61dd494f39f5f166f02580ec584b`. Its redistribution terms have not been established. The public source tree excludes that binary and APKs or bundles that include it. See the upstream project notice at [martoreto/aauto-sdk](https://github.com/martoreto/aauto-sdk).

## Gradle wrapper

Gradle 8.11.1 wrapper scripts and JAR retain their upstream notices. See the copies of [LICENSE](gradle/wrapper/LICENSE) and [NOTICE](gradle/wrapper/NOTICE). The distribution checksum is pinned in `gradle/wrapper/gradle-wrapper.properties`. [Official Gradle checksums](https://gradle.org/release-checksums/)

## AndroidX and Kotlin

Dependencies are declared in `app/build.gradle`. AndroidX components are distributed by Google under their published Apache 2.0 notices. Kotlin standard library is distributed by JetBrains under Apache 2.0. Dependency versions are pinned for this experiment; no public publication or affiliation with Fermata, APTV, Google, or JetBrains is implied.
