package com.sinelynx.bricktransporter.core.model.entity

import kotlinx.serialization.Serializable

@Serializable
data class ProjectRegion(
    val no: String,
    val name: String,
    val parentNo: String,
)

data class ProjectTreeNode(
    val no: String,
    val name: String,
    val parentNo: String,
    val children: List<ProjectTreeNode> = emptyList(),
)

fun List<ProjectRegion>.toProjectTree(): List<ProjectTreeNode> {
    val regions = filter { it.no.isNotBlank() }.distinctBy(ProjectRegion::no)
    val regionIds = regions.mapTo(mutableSetOf(), ProjectRegion::no)
    val childrenByParent = regions.groupBy(ProjectRegion::parentNo)

    fun buildNode(region: ProjectRegion, ancestors: Set<String>): ProjectTreeNode {
        val nextAncestors = ancestors + region.no
        val children = childrenByParent[region.no].orEmpty()
            .filterNot { it.no in nextAncestors }
            .map { buildNode(it, nextAncestors) }
        return ProjectTreeNode(
            no = region.no,
            name = region.name,
            parentNo = region.parentNo,
            children = children,
        )
    }

    return regions
        .filter { it.parentNo == ROOT_PARENT_NO || it.parentNo.isBlank() || it.parentNo !in regionIds }
        .map { buildNode(it, emptySet()) }
}

private const val ROOT_PARENT_NO = "0"
