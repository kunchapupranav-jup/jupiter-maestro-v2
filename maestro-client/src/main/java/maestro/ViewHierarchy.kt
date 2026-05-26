/*
 *
 *  Copyright (c) 2022 mobile.dev inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *
 */

package maestro

import maestro.UiElement.Companion.toUiElement

@JvmInline
value class ViewHierarchy(val root: TreeNode) {
    companion object {
        fun from(driver: Driver, excludeKeyboardElements: Boolean): ViewHierarchy {
            val deviceInfo = driver.deviceInfo()
            val root = driver.contentDescriptor(excludeKeyboardElements).let {
                val filtered = it.filterOutOfBounds(
                    width = deviceInfo.widthGrid,
                    height = deviceInfo.heightGrid
                )
                filtered ?: it
            }
            return ViewHierarchy(root)
        }
    }

    fun isVisible(node: TreeNode): Boolean {
        if (!node.attributes.containsKey("bounds")) {
            return false
        }

        val bounds = node.toUiElement().bounds
        val center = bounds.center()

        // Check if the element is the topmost at its center point
        val elementAtPosition = getElementAt(root, center.x, center.y)
        if (node == elementAtPosition) return true

        // Check if the element at position is a child/descendant of our target node
        // (e.g., a TextView inside a clickable Button — the button is still "visible")
        if (elementAtPosition != null && isDescendantOf(elementAtPosition, node)) return true

        // Check if our target node is a descendant of the element at position
        // (e.g., an overlay parent covers the center but our element is still interactable)
        if (elementAtPosition != null && isDescendantOf(node, elementAtPosition)) return true

        return false
    }

    private fun isDescendantOf(node: TreeNode, potentialAncestor: TreeNode): Boolean {
        return potentialAncestor.children.any { child ->
            child == node || isDescendantOf(node, child)
        }
    }

    fun refreshElement(node: TreeNode): TreeNode? {
        val matches = root.aggregate()
            .filter {
                (it.attributes - "bounds") == (node.attributes - "bounds")
            }

        if (matches.isEmpty()) {
            return null
        }

        if (matches.size == 1) {
            return matches[0]
        }

        // When multiple elements share identical attributes (e.g. repeated list items),
        // pick the one whose bounds are closest to the original element's bounds.
        val originalBounds = node.attributes["bounds"] ?: return matches[0]
        return matches.minByOrNull { candidate ->
            val candidateBounds = candidate.attributes["bounds"] ?: return@minByOrNull Int.MAX_VALUE
            boundsDifference(originalBounds, candidateBounds)
        }
    }

    private fun boundsDifference(a: String, b: String): Int {
        // Bounds format: "[x1,y1][x2,y2]"
        val regex = """\[(\d+),(\d+)\]\[(\d+),(\d+)\]""".toRegex()
        val matchA = regex.find(a) ?: return Int.MAX_VALUE
        val matchB = regex.find(b) ?: return Int.MAX_VALUE
        val (ax1, ay1, ax2, ay2) = matchA.destructured
        val (bx1, by1, bx2, by2) = matchB.destructured
        return kotlin.math.abs(ax1.toInt() - bx1.toInt()) +
                kotlin.math.abs(ay1.toInt() - by1.toInt()) +
                kotlin.math.abs(ax2.toInt() - bx2.toInt()) +
                kotlin.math.abs(ay2.toInt() - by2.toInt())
    }

    fun getElementAt(
        node: TreeNode,
        x: Int,
        y: Int
    ): TreeNode? {
        return node
            .children
            .asReversed()
            .asSequence()
            .mapNotNull {
                val elementWithinChild = if (it.children.isNotEmpty()) {
                    getElementAt(it, x, y)
                } else {
                    null
                }

                elementWithinChild
                    ?: if (it.attributes.containsKey("bounds")) {
                        val bounds = it.toUiElement().bounds

                        if (bounds.contains(x, y)) {
                            it
                        } else {
                            null
                        }
                    } else {
                        null
                    }
            }
            .firstOrNull()
    }

    fun aggregate(): List<TreeNode> {
        return root.aggregate()
    }
}

fun TreeNode.filterOutOfBounds(width: Int, height: Int): TreeNode? {
    if (attributes.containsKey("ignoreBoundsFiltering") && attributes["ignoreBoundsFiltering"] == "true") {
        return this
    }

    val filtered = children.mapNotNull {
        it.filterOutOfBounds(width, height)
    }.toList()

    // parent can have missing bounds
    val element = kotlin.runCatching { toUiElement() }.getOrNull()
    val visiblePercentage = element?.getVisiblePercentage(width, height) ?: 0.0

    if (visiblePercentage < 0.1 && filtered.isEmpty()) {
        return null
    }

    return TreeNode(
        attributes = attributes,
        children = filtered,
        clickable = clickable,
        enabled = enabled,
        focused = focused,
        checked = checked,
        selected = selected
    )
}


