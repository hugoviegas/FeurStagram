package com.feurstagram.extension;

/** Hinsta-only release identity; never changes Instagram's package or wire version. */
final class ReleaseVersion {

    private ReleaseVersion() {}

    /**
     * The release a build of Instagram {@code base} is published as: the base plus
     * the Hinsta build number ("460.0.0.0.55.14"), matching the release tag
     * "v460-0-0-0-55-14" the workflow publishes. An unstamped local build keeps
     * the bare base.
     */
    static String forInstagram(String base) {
        if (base == null) return null;
        return BuildInfo.BUILD > 0 ? base + "." + BuildInfo.BUILD : base;
    }
}
