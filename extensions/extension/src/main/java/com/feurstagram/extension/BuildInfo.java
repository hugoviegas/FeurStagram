package com.feurstagram.extension;

/**
 * Hinsta build number, stamped by the GitHub Actions workflow (the run number)
 * right before the build. 0 means a local build that was never stamped.
 *
 * The updater compares Instagram's version plus this number, so a new Hinsta
 * build on the same Instagram version still shows up as an update.
 */
final class BuildInfo {

    private BuildInfo() {}

    static final int BUILD = 0;
}
