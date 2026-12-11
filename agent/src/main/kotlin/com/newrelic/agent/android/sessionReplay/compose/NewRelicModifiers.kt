package com.newrelic.agent.android.sessionReplay.compose

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics

/**
 * NewRelic Compose modifiers for controlling session replay privacy behavior
 *
 * Privacy tags are hierarchical and automatically apply to all child elements within
 * a container. A child can add privacy on top of its parent's setting, but it cannot
 * loosen it: a parent's mask always wins over a child's unmask.
 *
 * Privacy tags affect both visual content and touch interactions:
 * - Masked elements will have their text/content hidden in session replay
 * - Touch events on masked elements will use a generic ID (preventing individual tracking)
 *
 * Example:
 * ```
 * Column(modifier = Modifier.newRelicMask()) {
 *     Text("This is masked") // Inherits mask from parent Column
 *     Text("Also masked")    // Inherits mask from parent Column
 *     Button(onClick = {}) { Text("Sensitive Button") } // Touches are masked too
 *     Text("Still masked", modifier = Modifier.newRelicUnmask()) // Parent mask wins over child unmask
 * }
 * ```
 */
object NewRelicModifiers {

    /**
     * Modifier that marks a Compose element to be masked in session replay.
     * This will prevent the content from being visible in session replay recordings
     * and mask touch interactions on this element.
     *
     * When applied to a container (Column, Row, Box), all child elements will
     * automatically be masked, including children that use newRelicUnmask():
     * a parent's mask always wins over a child's unmask.
     *
     * Effects:
     * - Visual content (text, images) will be hidden or redacted
     * - Touch events will use a generic masked ID instead of the element's unique ID
     *
     * @return Modified Modifier with masking semantics
     */
    fun Modifier.newRelicMask(): Modifier = this.semantics {
        newRelicPrivacy = ComposeSessionReplayConstants.PrivacyTags.MASK
    }

    /**
     * Modifier that marks a Compose element to be unmasked in session replay.
     * This will ensure the content and touch interactions are visible even when
     * global masking is enabled. It has no effect under a masked parent container:
     * a parent's mask always wins over a child's unmask.
     *
     * Effects:
     * - Visual content will be captured normally
     * - Touch events will use the element's actual ID for tracking
     *
     * @return Modified Modifier with unmasking semantics
     */
    fun Modifier.newRelicUnmask(): Modifier = this.semantics {
        newRelicPrivacy = ComposeSessionReplayConstants.PrivacyTags.UNMASK
    }

    /**
     * Modifier that marks a Compose element to be blocked in session replay.
     * Blocked elements are replaced with a black rectangle, and all children
     * are completely hidden from the replay recording.
     *
     * When applied to a container (Column, Row, Box), the entire subtree is
     * replaced with a single black rectangle — no child content is captured.
     *
     * Effects:
     * - Element renders as a solid black rectangle in replay
     * - All child elements are excluded from the replay tree
     * - Touch events inside the blocked area are suppressed
     *
     * @return Modified Modifier with blocking semantics
     */
    fun Modifier.newRelicBlock(): Modifier = this.semantics {
        newRelicPrivacy = ComposeSessionReplayConstants.PrivacyTags.BLOCK
    }

    /**
     * Modifier that applies custom NewRelic privacy behavior.
     *
     * @param privacyValue Custom privacy value ("nr-mask", "nr-unmask", or custom tag)
     * @return Modified Modifier with custom privacy semantics
     */
    fun Modifier.newRelicPrivacy(privacyValue: String): Modifier = this.semantics {
        newRelicPrivacy = privacyValue
    }
}