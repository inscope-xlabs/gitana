package com.inscopexlabs.gitana.bbranch.di

/**
 * The composition root of the Build Branch module.
 *
 * The graph builds the workflow, the provider adapter, the stores and the ViewModel, and it
 * does so with constructor injection only. Nothing in the module reaches for a global, so a
 * test can build the same objects with fakes (coding standards, Standard 2, Stage 5).
 */
class BuildBranchGraph {

    /**
     * Builds the ViewModel the screen uses.
     */
    fun buildViewModel(): com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel =
        TODO("Standard 1, Stage 2: wire the ports, the coordinator and the ViewModel.")
}
