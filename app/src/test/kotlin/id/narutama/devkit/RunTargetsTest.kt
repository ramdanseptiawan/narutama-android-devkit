package id.narutama.devkit

import id.narutama.devkit.core.model.BuildModule
import id.narutama.devkit.core.model.BuildVariant
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.RunTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RunTargetsTest {
    private val app = BuildModule(":app", variants = listOf(BuildVariant("debug", true), BuildVariant("release", false)))

    @Test fun onlyDebuggableVariantCanBeSelected() {
        val model = ProjectBuildModel(listOf(app))
        assertEquals(listOf(RunTarget(":app", "debug")), debugTargets(model))
        assertEquals(RunTarget(":app", "debug"), resolveRunTarget(model, ":removed/debug"))
    }

    @Test fun ambiguousModulesRequireAnExplicitChoice() {
        val model = ProjectBuildModel(listOf(app, app.copy(path = ":other")))
        assertNull(resolveRunTarget(model, null))
        assertNull(resolveRunTarget(model, ":app/release"))
        assertEquals(RunTarget(":other", "debug"), resolveRunTarget(model, ":other/debug"))
    }
}
