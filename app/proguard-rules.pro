# Module-specific keep rules are declared in each library module's consumer-rules.pro.

# Glance renders vectors without a Compose UI owner or its shared graphics cache.
# Keep this application-wide R8 assumption aligned with ComposeCompatibility.initialize().
-assumevalues class androidx.compose.ui.ComposeUiFlags {
    public static boolean isVectorDrawCacheSharingEnabled return false;
}
