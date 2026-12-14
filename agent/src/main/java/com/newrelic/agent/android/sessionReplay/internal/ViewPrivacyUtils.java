package com.newrelic.agent.android.sessionReplay.internal;

import android.view.View;
import android.view.ViewParent;

import com.newrelic.agent.android.R;
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration;
import com.newrelic.agent.android.sessionReplay.SessionReplayLocalConfiguration;
import com.newrelic.agent.android.sessionReplay.compose.ComposeSessionReplayConstants;

import java.util.Objects;
import java.util.Set;

/**
 * Shared privacy tag utilities for Android Views.
 * Centralizes tag detection logic used by capture and touch handling.
 */
public final class ViewPrivacyUtils {

    private ViewPrivacyUtils() {}

    /**
     * Single decision point for "should this view's content be masked?".
     * <p>
     * Masked when the view has any mask override, or when the masking mode masks the content and
     * the view has no unmask override. A view with BOTH a mask and an unmask override is
     * therefore always masked (documented masking rule 3), whatever the mode says.
     *
     * @param modeMasks         the configured masking mode masks this kind of content
     * @param hasMaskOverride   the view has any mask override (tag, inherited, tag rule, class rule)
     * @param hasUnmaskOverride the view has any unmask override
     */
    public static boolean shouldMask(boolean modeMasks, boolean hasMaskOverride, boolean hasUnmaskOverride) {
        return hasMaskOverride || (modeMasks && !hasUnmaskOverride);
    }

    /**
     * Returns the effective privacy tag for a view, resolving three slots:
     * the view's own {@code android:tag}, the customer-settable {@code R.id.newrelic_privacy},
     * and the agent-written {@code R.id.newrelic_privacy_inherited} cascade state.
     * <p>
     * Precedence is block, then mask, then unmask. A non-privacy String {@code android:tag}
     * (for example "container") is returned only when no privacy keyword is present, so it can
     * never shadow an inherited mask.
     */
    public static String getEffectivePrivacyTag(View view) {
        Object own = view.getTag();
        Object applied = view.getTag(R.id.newrelic_privacy);
        Object inherited = view.getTag(R.id.newrelic_privacy_inherited);

        if (matches(ComposeSessionReplayConstants.PrivacyTags.BLOCK, own, applied, inherited)) {
            return ComposeSessionReplayConstants.PrivacyTags.BLOCK;
        }
        if (matches(ComposeSessionReplayConstants.PrivacyTags.MASK, own, applied, inherited)) {
            return ComposeSessionReplayConstants.PrivacyTags.MASK;
        }
        if (matches(ComposeSessionReplayConstants.PrivacyTags.UNMASK, own, applied, inherited)) {
            return ComposeSessionReplayConstants.PrivacyTags.UNMASK;
        }

        if (own instanceof String) {
            return (String) own;
        }
        if (applied instanceof String) {
            return (String) applied;
        }
        return "";
    }

    private static boolean matches(String keyword, Object a, Object b, Object c) {
        return keyword.equals(a) || keyword.equals(b) || keyword.equals(c);
    }

    /**
     * What this view hands to its children: MASK if it inherited or carries a mask, else UNMASK
     * if it inherited or carries an unmask, else null. "Carries" means the view's own
     * {@code android:tag} or customer-set {@code R.id.newrelic_privacy}; the agent-written
     * inherited slot is deliberately not read here. Mask beats unmask, so a parent's mask wins
     * over a child's unmask (documented masking rule 4).
     */
    public static String cascadeTag(View view, String inheritedTag) {
        Object own = view.getTag();
        Object applied = view.getTag(R.id.newrelic_privacy);

        if (ComposeSessionReplayConstants.PrivacyTags.MASK.equals(inheritedTag)
                || ComposeSessionReplayConstants.PrivacyTags.MASK.equals(own)
                || ComposeSessionReplayConstants.PrivacyTags.MASK.equals(applied)) {
            return ComposeSessionReplayConstants.PrivacyTags.MASK;
        }
        if (ComposeSessionReplayConstants.PrivacyTags.UNMASK.equals(inheritedTag)
                || ComposeSessionReplayConstants.PrivacyTags.UNMASK.equals(own)
                || ComposeSessionReplayConstants.PrivacyTags.UNMASK.equals(applied)) {
            return ComposeSessionReplayConstants.PrivacyTags.UNMASK;
        }
        return null;
    }

    /**
     * Whether the view matches a mask tag rule or a mask class rule, from either the server
     * or the local configuration. The view's own {@code android:tag} is compared with the tag
     * rules; the class rules match the view's class or any of its superclasses.
     * <p>
     * A view that matches is treated like one carrying {@code nr-mask}: it hands MASK down to
     * its children, so an ancestor's {@code nr-unmask} cannot reveal them.
     */
    public static boolean matchesMaskRule(View view, SessionReplayConfiguration config,
                                          SessionReplayLocalConfiguration localConfig) {
        Object tag = view.getTag();
        if (tag != null) {
            String tagName = tag.toString();
            if ((config != null && config.shouldMaskViewTag(tagName))
                    || (localConfig != null && localConfig.shouldMaskViewTag(tagName))) {
                return true;
            }
        }
        return matchesClass(view, config != null ? config.getMaskedViewClasses() : null)
                || matchesClass(view, localConfig != null ? localConfig.getMaskedViewClasses() : null);
    }

    private static boolean matchesClass(View view, Set<String> viewClasses) {
        if (viewClasses == null || viewClasses.isEmpty()) {
            return false;
        }
        for (Class<?> clazz = view.getClass(); clazz != null; clazz = clazz.getSuperclass()) {
            if (viewClasses.contains(clazz.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Records (or, with null, clears) the cascade state this view inherited. Only the agent's
     * private slot is written; customer-set tags are never modified. Skips the write when the
     * value is unchanged so untagged views do not allocate a keyed-tag array on every capture.
     */
    public static void setInheritedTag(View view, String inheritedTag) {
        if (!Objects.equals(view.getTag(R.id.newrelic_privacy_inherited), inheritedTag)) {
            view.setTag(R.id.newrelic_privacy_inherited, inheritedTag);
        }
    }

    public static boolean isBlocked(View view) {
        return ComposeSessionReplayConstants.PrivacyTags.BLOCK.equals(getEffectivePrivacyTag(view));
    }

    public static boolean isMasked(View view) {
        return ComposeSessionReplayConstants.PrivacyTags.MASK.equals(getEffectivePrivacyTag(view));
    }

    public static boolean isUnmasked(View view) {
        return ComposeSessionReplayConstants.PrivacyTags.UNMASK.equals(getEffectivePrivacyTag(view));
    }

    /**
     * Walks up the View hierarchy to check if any ancestor is blocked.
     */
    public static boolean hasBlockedAncestor(View view) {
        View current = view;
        while (current != null) {
            if (isBlocked(current)) {
                return true;
            }
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
        }
        return false;
    }
}
