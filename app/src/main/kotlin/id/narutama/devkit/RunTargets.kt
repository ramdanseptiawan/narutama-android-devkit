package id.narutama.devkit

import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.RunTarget

internal fun debugTargets(model: ProjectBuildModel): List<RunTarget> = model.modules.flatMap { module ->
    module.variants.filter { it.debuggable }.map { RunTarget(module.path, it.name) }
}

internal fun resolveRunTarget(model: ProjectBuildModel, saved: String?): RunTarget? {
    val targets = debugTargets(model)
    return targets.firstOrNull { "${it.module}/${it.variant}" == saved } ?: targets.singleOrNull()
}
