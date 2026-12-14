package com.newrelic.agent.android.sessionReplay.capture;

import android.graphics.Point;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;

import androidx.compose.ui.platform.AndroidComposeView;

import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.sessionReplay.compose.ComposeSessionReplayConstants;
import com.newrelic.agent.android.sessionReplay.compose.ComposeTreeCapture;
import com.newrelic.agent.android.sessionReplay.internal.ViewPrivacyUtils;
import com.newrelic.agent.android.sessionReplay.viewMapper.SessionReplayViewThingyInterface;
import com.newrelic.agent.android.util.ComposeChecker;

import java.util.ArrayList;

public class SessionReplayCapture {
    private SessionReplayThingyRecorder recorder;
    private ComposeTreeCapture composeTreeCapture;
    private final AgentConfiguration config;

    public SessionReplayCapture(AgentConfiguration config) {
        this.config = config;
        this.recorder = new SessionReplayThingyRecorder(config);
        this.composeTreeCapture = new ComposeTreeCapture(recorder);
    }

    public SessionReplayViewThingyInterface capture(View rootView, AgentConfiguration agentConfiguration) {
        return recursivelyCapture(rootView, null);
    }

    /**
     * @param inheritedTag the privacy keyword (mask or unmask) handed down by this view's
     *                     ancestors, or null when it inherits nothing
     */
    private SessionReplayViewThingyInterface recursivelyCapture(View rootView, String inheritedTag) {
        // Check if this view is blocked — return a black rectangle with no children
        if (ViewPrivacyUtils.isBlocked(rootView)) {
            return recorder.recordBlockedView(rootView);
        }

        // Record what this view inherited (clearing it when nothing is inherited) in the agent's
        // private slot, then work out what its own children inherit. Computing the child state
        // here, before recursing, means a whole subtree is correct on the first pass and a
        // descendant's own android:tag cannot reset the cascade. Customer-set tags are never written.
        ViewPrivacyUtils.setInheritedTag(rootView, inheritedTag);
        // A view matched by a mask tag or class rule hands MASK down, the same as nr-mask.
        String childInheritedTag = ViewPrivacyUtils.matchesMaskRule(rootView,
                config.getSessionReplayConfiguration(), config.getSessionReplayLocalConfiguration())
                ? ComposeSessionReplayConstants.PrivacyTags.MASK
                : ViewPrivacyUtils.cascadeTag(rootView, inheritedTag);

        ArrayList<SessionReplayViewThingyInterface> childThingies = new ArrayList<>();

        if(rootView instanceof ViewGroup) {
            if(ComposeChecker.isComposeUsed(rootView.getContext()) && rootView instanceof AndroidComposeView) {
                SessionReplayViewThingyInterface thingy = composeTreeCapture.captureComposeView((AndroidComposeView) rootView);
                return thingy;
            }
            for(int i = 0; i < ((ViewGroup) rootView).getChildCount(); i++) {
                View child = ((ViewGroup) rootView).getChildAt(i);

                // Defensive null check - getChildAt can return null in rare concurrent modification cases
                if (child == null || !shouldRecordView(child)) {
                    continue;
                }

                childThingies.add(recursivelyCapture(child, childInheritedTag));
            }
        }

        SessionReplayViewThingyInterface thingy = recorder.recordView(rootView);
        thingy.setSubviews(childThingies);

        return thingy;
    }

    private boolean shouldRecordView(View child) {

        Rect rootView = new Rect();
        Point point = new Point();

        return child.getGlobalVisibleRect(rootView, point) && child.getVisibility() == View.VISIBLE && child.getAlpha() > 0;
    }
}


