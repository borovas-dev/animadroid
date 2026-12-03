plugins { alias(libs.plugins.animadroid.android.library); alias(libs.plugins.animadroid.hilt) }
dependencies {
    api(project(":provider:api")); implementation(project(":provider:common")); implementation(project(":core:network")); implementation(project(":core:remoteconfig"))
    testImplementation(libs.okhttp.mockwebserver)
}
