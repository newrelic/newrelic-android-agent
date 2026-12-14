package com.newrelic.agent.android.sessionReplay.viewMapper;

import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.text.InputType;
import android.widget.TextView;

import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.sessionReplay.internal.NewRelicIdGenerator;
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration;
import com.newrelic.agent.android.sessionReplay.SessionReplayLocalConfiguration;
import com.newrelic.agent.android.sessionReplay.internal.TextViewUtil;
import com.newrelic.agent.android.sessionReplay.internal.ViewPrivacyUtils;
import com.newrelic.agent.android.sessionReplay.models.Attributes;
import com.newrelic.agent.android.sessionReplay.models.IncrementalEvent.MutationRecord;
import com.newrelic.agent.android.sessionReplay.models.IncrementalEvent.RRWebMutationData;
import com.newrelic.agent.android.sessionReplay.models.RRWebElementNode;
import com.newrelic.agent.android.sessionReplay.models.RRWebTextNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

// Assuming SessionReplayViewThingy is an interface or abstract class in Java
// and ViewDetails is a separate class in your project.
public class SessionReplayTextViewThingy implements SessionReplayViewThingyInterface { // Assuming this interface exists
    private static final AgentLog log = AgentLogManager.getAgentLog();
    private List<? extends SessionReplayViewThingyInterface> subviews = new ArrayList<>();
    private ViewDetails viewDetails;

    public boolean shouldRecordSubviews = false;
    private String labelText;
    private float fontSize;
    private String fontName;
    private String fontFamily;
    private String textColor;
    private String textAlign;
    protected SessionReplayLocalConfiguration sessionReplayLocalConfiguration;
    protected SessionReplayConfiguration sessionReplayConfiguration;
    protected final int textNodeId;

    public SessionReplayTextViewThingy(ViewDetails viewDetails, TextView view, AgentConfiguration agentConfiguration) {
        this.sessionReplayLocalConfiguration = agentConfiguration.getSessionReplayLocalConfiguration();
        this.sessionReplayConfiguration = agentConfiguration.getSessionReplayConfiguration();
        this.viewDetails = viewDetails;
        this.textNodeId = getStableNodeId(view, "NewRelicSessionReplayTextNodeId");

        // Get the raw text from the TextView
        String rawText = view.getText() != null ? view.getText().toString() : "";

        // Passwords are always masked, regardless of configuration, tags or rules (NR-650487).
        boolean isPassword = isPasswordInputType(view.getInputType());

        // For non-password fields, check if it's actually an editable input field
        // Use instanceof EditText to determine if it's user input vs static text
        boolean isEditableInput = view instanceof android.widget.EditText;
        boolean shouldMaskText = isEditableInput
            ? (sessionReplayConfiguration.isMaskUserInputText())
            : (sessionReplayConfiguration.isMaskApplicationText());

        // Apply masking if needed. A password is masked without consulting nr-unmask tags, unmask
        // tag rules or unmask class rules (local or server-side), so no override can reveal it.
        this.labelText = isPassword
                ? maskAll(rawText)
                : getMaskedTextIfNeeded(view, rawText, shouldMaskText);

        this.fontSize = view.getTextSize() / view.getContext().getResources().getDisplayMetrics().density;
        Typeface typeface = view.getTypeface();

        this.fontName = "default";
        this.fontFamily = getFontFamily(typeface);

        // First check if gravity is set to something that would affect alignment
        this.textAlign = resolveAlignmentFromGravity(view);

        // If textAlignment is explicitly set, it takes precedence over gravity
        switch (view.getTextAlignment()) {
            case TextView.TEXT_ALIGNMENT_CENTER:
                this.textAlign = "center";
                break;
            case TextView.TEXT_ALIGNMENT_TEXT_END:
            case TextView.TEXT_ALIGNMENT_VIEW_END:
                this.textAlign = "right";
                break;
            case TextView.TEXT_ALIGNMENT_TEXT_START:
            case TextView.TEXT_ALIGNMENT_VIEW_START:
                this.textAlign = "left";
                break;
            case TextView.TEXT_ALIGNMENT_INHERIT:
            default:
                // Keep the alignment determined by gravity
                break;
        }

        // Extract text color with special handling for React Native TextViews
        int textColorInt = TextViewUtil.getTextColor(view);
        this.textColor = TextViewUtil.colorToRgbHex(textColorInt);


    }

    @Override
    public List<? extends SessionReplayViewThingyInterface> getSubviews() {
        return subviews;
    }

    @Override
    public void setSubviews(List<? extends SessionReplayViewThingyInterface> subviews) {
        this.subviews = subviews;
    }

    @Override
    public ViewDetails getViewDetails() {
        return viewDetails;
    }

    @Override
    public boolean shouldRecordSubviews() {
        return shouldRecordSubviews;
    }

    public String getLabelText() {
        return labelText;
    }

    public float getFontSize() {
        return fontSize;
    }

    public String getFontName() {
        return fontName;
    }

    public String getFontFamily() {
        return fontFamily;
    }

    public String getTextColor() {
        return textColor;
    }

    @Override
    public String getCssSelector() {
        return viewDetails.getCssSelector();
    }

    @SuppressLint("DefaultLocale")
    @Override
    public String generateCssDescription() {
        StringBuilder cssBuilder = new StringBuilder(viewDetails.generateCssDescription());
        cssBuilder.append("");
        generateTextCss(cssBuilder);

        return cssBuilder.toString();
    }

    @Override
    public String generateInlineCss() {
        StringBuilder cssBuilder = new StringBuilder(viewDetails.generateInlineCSS());
        cssBuilder.append(" ");
        generateTextCss(cssBuilder);
        return cssBuilder.toString();
    }

    private void generateTextCss(StringBuilder cssBuilder) {
        if (cssBuilder == null) {
            return;
        }
        try {
            String fontSizeStr;
            try {
                fontSizeStr = String.format(Locale.US, "%.2f", this.fontSize);
            } catch (Throwable t) {
                fontSizeStr = "0.00";
            }
            String fontFamilyPart = this.fontFamily != null ? this.fontFamily + " " : "";
            String color = this.textColor != null ? this.textColor : "000000";
            String alignment = this.textAlign != null ? this.textAlign : "left";

            String css = "white-space: pre-wrap;overflow: hidden;text-overflow: ellipsis;"
                    + "font-size: " + fontSizeStr + "px; "
                    + fontFamilyPart
                    + "color: #" + color + "; "
                    + "text-align: " + alignment + "; ";
            cssBuilder.append(css);
        } catch (Throwable t) {
            log.error("Failed to generate text CSS for session replay", t);
        }
    }

    @Override
    public RRWebElementNode generateRRWebNode() {
        RRWebTextNode textNode = new RRWebTextNode(this.labelText, false, textNodeId);

        Attributes attributes = new Attributes(viewDetails.getCssSelector());

        return new RRWebElementNode(attributes, RRWebElementNode.TAG_TYPE_DIV, viewDetails.viewId, new ArrayList<>(Collections.singletonList(textNode)));
    }

    @Override
    public List<MutationRecord> generateDifferences(SessionReplayViewThingyInterface other) {
        // Make sure this is not null and is of the same type
        if (!(other instanceof SessionReplayTextViewThingy)) {
            return Collections.emptyList();
        }

        // Create a map to store style differences
        java.util.Map<String, String> styleDifferences = new java.util.HashMap<>();

        if (other.getViewDetails() == null) {
            return Collections.emptyList();
        }

        ViewDetails otherViewDetails = (ViewDetails) other.getViewDetails();
        // Compare frames
        if (otherViewDetails != null && !viewDetails.frame.equals(otherViewDetails.frame)) {
            styleDifferences.put("left", otherViewDetails.frame.left + "px");
            styleDifferences.put("top", otherViewDetails.frame.top + "px");
            styleDifferences.put("width", otherViewDetails.frame.width() + "px");
            styleDifferences.put("height", otherViewDetails.frame.height() + "px");
        }

        // Compare background colors if available
        if (viewDetails.backgroundColor != null && otherViewDetails.backgroundColor != null) {
            if (!viewDetails.backgroundColor.equals(otherViewDetails.backgroundColor)) {
                styleDifferences.put("background-color", otherViewDetails.backgroundColor);
            }
        } else if (otherViewDetails != null && otherViewDetails.backgroundColor != null) {
            styleDifferences.put("background-color", otherViewDetails.backgroundColor);
        }

        // compare TextColor if available
        if(this.textColor != null) {
            String otherTextColor = ((SessionReplayTextViewThingy) other).getTextColor();
            if (otherTextColor != null && !this.textColor.equals(otherTextColor)) {
                styleDifferences.put("color", '#'+otherTextColor);
            }
        }

        if(this.fontFamily!= null) {
            String otherFontFamily = ((SessionReplayTextViewThingy) other).getFontFamily();
            if (otherFontFamily != null && !this.fontFamily.equals(otherFontFamily)) {
                String otherFontFamilyValue = extractFontFamilyValue(otherFontFamily);
                if (otherFontFamilyValue != null) {
                    styleDifferences.put("font-family", otherFontFamilyValue);
                }
            }
        }


        // Compare text alignment
        if(this.textAlign != null) {
            String otherTextAlign = ((SessionReplayTextViewThingy) other).textAlign;
            if (otherTextAlign != null && !this.textAlign.equals(otherTextAlign)) {
                styleDifferences.put("text-align", otherTextAlign);
            }
        }

        if (this.fontSize != ((SessionReplayTextViewThingy) other).getFontSize()) {
            styleDifferences.put("font-size", String.format(Locale.US, "%.2fpx", ((SessionReplayTextViewThingy) other).getFontSize()));
        }

        List<MutationRecord> mutations = new ArrayList<>();

        // Only emit an AttributeRecord when there are actual style differences
        if (!styleDifferences.isEmpty()) {
            Attributes attributes = new Attributes(viewDetails.getCSSSelector());
            attributes.setMetadata(styleDifferences);
            mutations.add(new RRWebMutationData.AttributeRecord(viewDetails.viewId, attributes));
        }

        // Check if label text has changed
        if (this.labelText != null && !this.labelText.equals(((SessionReplayTextViewThingy) other).getLabelText())) {
            mutations.add(new RRWebMutationData.TextRecord(textNodeId, ((SessionReplayTextViewThingy) other).getLabelText()));
        }

        return mutations;
    }

    @Override
    public List<RRWebMutationData.AddRecord> generateAdditionNodes(int parentId) {
        // We have to recreate the RRWebElementNode instead of calling the
        // method because that method automatically adds the text node as a
        // child. For adds, the text node should be it's own node.

        Attributes attributes = new Attributes(viewDetails.getCssSelector());

        RRWebElementNode viewNode =  new RRWebElementNode(
                attributes,
                RRWebElementNode.TAG_TYPE_DIV,
                viewDetails.viewId,
                new ArrayList<>());

        viewNode.attributes.metadata.put("style", generateInlineCss());

        RRWebTextNode textNode = new RRWebTextNode(this.labelText != null ? this.labelText : "", false, textNodeId);

        RRWebMutationData.AddRecord viewAddRecord = new RRWebMutationData.AddRecord(
                parentId,
                null,
                viewNode);

        RRWebMutationData.AddRecord textAddRecord = new RRWebMutationData.AddRecord(
                viewDetails.viewId,
                null,
                textNode);

        List<RRWebMutationData.AddRecord> adds = new ArrayList<>();
        adds.add(viewAddRecord);
        adds.add(textAddRecord);
        return adds;
    }

    @Override
    public int getViewId() {
        return viewDetails.viewId;
    }

    @Override
    public int getParentViewId() {
        return viewDetails.parentId;
    }

    /**
     * Extracts the font-family value (e.g. "monospace") from a CSS fragment of the
     * shape "font-family: monospace; font-weight: bold;". Returns null when the
     * fragment carries no font-family declaration. Required because {@link #fontFamily}
     * stores a multi-property declaration; emitting that as the value of an attribute
     * mutation produced "font-family: font-family: monospace;;" on the player.
     */
    private static String extractFontFamilyValue(String declaration) {
        if (declaration == null) {
            return null;
        }
        int prefix = declaration.indexOf("font-family:");
        if (prefix < 0) {
            return null;
        }
        int start = prefix + "font-family:".length();
        int end = declaration.indexOf(';', start);
        if (end < 0) {
            end = declaration.length();
        }
        String value = declaration.substring(start, end).trim();
        return value.isEmpty() ? null : value;
    }

    private String getFontFamily(Typeface typeface) {
        if (typeface == null) {
            return "font-weight: normal; font-style: normal;";
        }

        StringBuilder style = new StringBuilder();

        // Handle font family
        if (typeface.equals(Typeface.MONOSPACE)) {
            style.append("font-family: monospace;");
        } else if (typeface.equals(Typeface.SERIF)) {
            style.append("font-family: serif;");
        } else {
            // Default, SANS_SERIF, and custom typefaces
            style.append("font-family: sans-serif;");
        }

        // Handle font weight and style
        int typefaceStyle = typeface.getStyle();
        if ((typefaceStyle & Typeface.BOLD) != 0) {
            style.append(" font-weight: bold;");
        }
        if ((typefaceStyle & Typeface.ITALIC) != 0) {
            style.append(" font-style: italic;");
        }

        return style.toString();
    }

    /**
     * Resolves text alignment from the TextView's gravity property.
     * This is needed because gravity can also affect text alignment in addition to textAlignment.
     *
     * @param view The TextView to extract gravity alignment from
     * @return The CSS text-align value corresponding to the gravity
     */
    private String resolveAlignmentFromGravity(TextView view) {
        int gravity = view.getGravity();

        // Check horizontal gravity
        int horizontalGravity = gravity & android.view.Gravity.HORIZONTAL_GRAVITY_MASK;

        switch (horizontalGravity) {
            case android.view.Gravity.START:
            case android.view.Gravity.LEFT:
                return "left";
            case android.view.Gravity.END:
            case android.view.Gravity.RIGHT:
                return "right";
            case android.view.Gravity.CENTER:
            case android.view.Gravity.CENTER_HORIZONTAL:
                return "center";
            default:
                return "left"; // Default to left alignment
        }
    }

    /**
     * Helper method to mask text with asterisks if needed based on tags and configuration
     *
     * @param view The TextView containing the text
     * @param text The text to potentially mask
     * @param shouldMask Whether masking should be applied based on configuration
     * @return The original text or masked text depending on conditions
     */
    protected String getMaskedTextIfNeeded(TextView view, String text, boolean shouldMask) {
        // If text is empty, no need to mask
        if (text.isEmpty()) {
            return text;
        }

        // Overrides come from the view's own tag, the customer-set newrelic_privacy tag, the state
        // inherited from a masked ancestor (all resolved by ViewPrivacyUtils), and the configured
        // tag/class rules. Unmask overrides only apply in custom mode.
        boolean hasUnmaskOverride = false;
        if (Objects.equals(sessionReplayConfiguration.getMode(), "custom")) {
            hasUnmaskOverride = ViewPrivacyUtils.isUnmasked(view)
                    || (view.getTag() != null && (sessionReplayConfiguration.shouldUnmaskViewTag(view.getTag().toString()) || sessionReplayLocalConfiguration.shouldUnmaskViewTag(view.getTag().toString())))
                    || checkMaskUnMaskViewClass(sessionReplayConfiguration.getUnmaskedViewClasses(), view)
                    || checkMaskUnMaskViewClass(sessionReplayLocalConfiguration.getUnmaskedViewClasses(), view);
        }
        boolean hasMaskOverride = ViewPrivacyUtils.isMasked(view)
                || (view.getTag() != null && (sessionReplayConfiguration.shouldMaskViewTag(view.getTag().toString()) || sessionReplayLocalConfiguration.shouldMaskViewTag(view.getTag().toString())))
                || checkMaskUnMaskViewClass(sessionReplayConfiguration.getMaskedViewClasses(), view)
                || checkMaskUnMaskViewClass(sessionReplayLocalConfiguration.getMaskedViewClasses(), view);

        // Rule 3: any mask override wins over an unmask override on the same view.
        if (ViewPrivacyUtils.shouldMask(shouldMask, hasMaskOverride, hasUnmaskOverride)) {
            return maskAll(text);
        }

        // Return original text if no masking needed
        return text;
    }

    /**
     * Whether the input type is one of the four password types: text password, visible password,
     * web password, or number password.
     *
     * <p>The input class has to be checked together with the variation. Variation {@code 0x10} is
     * {@code TYPE_NUMBER_VARIATION_PASSWORD} for numbers, but also {@code TYPE_TEXT_VARIATION_URI}
     * for text and {@code TYPE_DATETIME_VARIATION_DATE} for dates, which are not passwords.
     */
    static boolean isPasswordInputType(int inputType) {
        int inputClass = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;

        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        return inputClass == InputType.TYPE_CLASS_NUMBER
                && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    /**
     * Replaces every character of the text with an asterisk.
     */
    private static String maskAll(String text) {
        StringBuilder maskedText = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            maskedText.append('*');
        }
        return maskedText.toString();
    }

    private boolean checkMaskUnMaskViewClass(Set<String> viewClasses, TextView view) {

        Class clazz = view.getClass();

        while (clazz!= null) {
            if (viewClasses != null && viewClasses.contains(clazz.getName())) {
                return true;
            }
            clazz = clazz.getSuperclass();
        }
        return false;
    }

    @Override
    public boolean hasChanged(SessionReplayViewThingyInterface other) {
        // Quick check: if it's not the same type, it has changed
        if (other == null || !(other instanceof SessionReplayTextViewThingy)) {
            return true;
        }

        // Compare using hashCode (which should reflect the content)
        return this.hashCode() != other.hashCode();
    }

    private static int getStableNodeId(android.view.View view, String tagName) {
        int keyCode = tagName.hashCode();
        Integer idValue = (Integer) view.getTag(keyCode);
        if (idValue == null) {
            idValue = NewRelicIdGenerator.generateId();
            view.setTag(keyCode, idValue);
        }
        return idValue;
    }

}