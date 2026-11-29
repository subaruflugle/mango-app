// Adapted from https://github.com/mihonapp/mihon
// Copyright The Mihon Open Source Project, Apache License 2.0
package eu.kanade.tachiyomi.source

/**
 * A factory for creating sources at runtime.
 */
interface SourceFactory {
    /**
     * Create a new copy of the sources
     * @return The created sources
     */
    fun createSources(): List<Source>
}
