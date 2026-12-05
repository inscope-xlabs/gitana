package com.inscopexlabs.gitana.bbranch.di

import android.content.Context
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.storage.ArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator

/**
 * The composition root of the Build Branch module.
 *
 * The graph builds the workflow, the provider adapter, the stores and the ViewModel, and it
 * does so with constructor injection only. Nothing in the module reaches for a global, so a
 * test can build the same objects with fakes (coding standards, Standard 2, Stage 5).
 */
class BuildBranchGraph(
    context: Context,
    private val clipboard: BuildBranchClipboard,
    private val gitHubPort: BBranchGitHubPort = InMemoryGitHubPort(),
    private val artifactStore: ArtifactStore = InMemoryArtifactStore(),
    private val identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
) {

    /** The token holder that the provider adapter and the ViewModel share. */
    val tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource()

    /** The coordinator that owns the workflow of the POC. */
    val coordinator: BuildBranchCoordinator = BuildBranchCoordinator(
        gitHub = gitHubPort,
        artifacts = artifactStore,
        identity = identity,
        promptBuilder = AgentPromptBuilder(),
    )

    /**
     * Builds the ViewModel the screen uses.
     */
    fun buildViewModel(): BuildBranchViewModel = BuildBranchViewModel(
        coordinator = coordinator,
        tokenSource = tokenSource,
        clipboard = clipboard,
    )
}
