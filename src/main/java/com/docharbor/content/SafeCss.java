package com.docharbor.content;

import com.helger.css.ECSSVersion;
import com.helger.css.decl.AbstractHasTopLevelRules;
import com.helger.css.decl.CSSDeclaration;
import com.helger.css.decl.CSSExpression;
import com.helger.css.decl.CSSExpressionMemberFunction;
import com.helger.css.decl.CSSExpressionMemberTermURI;
import com.helger.css.decl.CSSMediaRule;
import com.helger.css.decl.CSSStyleRule;
import com.helger.css.reader.CSSReader;
import com.helger.css.reader.CSSReaderDeclarationList;
import com.helger.css.reader.CSSReaderSettings;
import com.helger.css.handler.DoNothingCSSParseExceptionCallback;
import com.helger.css.reader.errorhandler.ThrowingCSSParseErrorHandler;
import com.helger.css.reader.errorhandler.DoNothingCSSInterpretErrorHandler;
import com.helger.css.writer.CSSWriterSettings;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SafeCss {
    private static final CSSWriterSettings SETTINGS = new CSSWriterSettings(ECSSVersion.CSS30, false).setQuoteURLs(false);
    private static final Set<String> PROPERTIES = new HashSet<>(Arrays.asList(("color background background-color background-image opacity display position top right bottom left inset z-index float clear width min-width max-width height min-height max-height margin margin-top margin-right margin-bottom margin-left padding padding-top padding-right padding-bottom padding-left border border-top border-right border-bottom border-left border-width border-style border-color border-radius box-sizing box-shadow outline outline-offset overflow overflow-x overflow-y font font-family font-size font-style font-weight font-variant line-height letter-spacing word-spacing white-space word-break overflow-wrap text-align text-decoration text-indent text-transform text-shadow vertical-align list-style list-style-type list-style-position border-collapse border-spacing table-layout caption-side content visibility flex flex-basis flex-direction flex-flow flex-grow flex-shrink flex-wrap align-content align-items align-self justify-content justify-items justify-self gap row-gap column-gap grid grid-template grid-template-columns grid-template-rows grid-template-areas grid-auto-flow grid-auto-columns grid-auto-rows grid-column grid-row grid-area order transform transform-origin aspect-ratio object-fit object-position fill fill-opacity fill-rule stroke stroke-width stroke-linecap stroke-linejoin stroke-dasharray stroke-dashoffset stroke-opacity stop-color stop-opacity clip-path text-anchor dominant-baseline").split(" ")));
    private static final Set<String> FUNCTIONS = new HashSet<>(Arrays.asList(("rgb rgba hsl hsla hwb lab lch oklab oklch color color-mix calc min max clamp env linear-gradient radial-gradient conic-gradient repeating-linear-gradient repeating-radial-gradient repeating-conic-gradient translate translatex translatey translatez translate3d scale scalex scaley scalez scale3d rotate rotatex rotatey rotatez rotate3d skew skewx skewy matrix matrix3d perspective repeat minmax fit-content counter counters symbols").split(" ")));
    private static final Pattern ESCAPE = Pattern.compile("\\\\([0-9a-fA-F]{1,6})(?:\\r\\n|[ \\t\\r\\n\\f])?|\\\\([^\\r\\n\\f])");
    private final AnalysisContext context;
    SafeCss(AnalysisContext context) { this.context = context; }

    String declarations(String source, boolean svg) {
        if (!bounded(source)) return "";
        try {
            var parsed = CSSReaderDeclarationList.readFromString(decode(source), readerSettings());
            if (parsed == null) { warn(); return ""; }
            StringBuilder result = new StringBuilder();
            for (CSSDeclaration declaration : parsed.getAllDeclarations()) append(result, declaration, svg);
            return result.toString();
        } catch (RuntimeException exception) { warn(); return ""; }
    }

    String stylesheet(String source) {
        if (!bounded(source)) return "";
        try {
            var parsed = CSSReader.readFromStringReader(decode(source), readerSettings());
            if (parsed == null) { warn(); return ""; }
            if (!parsed.getAllImportRules().isEmpty() || !parsed.getAllNamespaceRules().isEmpty()) warn();
            return rules(parsed, 0);
        } catch (RuntimeException exception) { warn(); return ""; }
    }

    private String rules(AbstractHasTopLevelRules source, int depth) {
        if (depth > 16) { warn(); return ""; }
        StringBuilder result = new StringBuilder();
        for (var rule : source.getAllRules()) {
            if (rule instanceof CSSStyleRule style) {
                String selector = style.getSelectorsAsCSSString(SETTINGS, 0);
                if (selector.length() > 2000 || selector.contains("<") || selector.contains("@") || selector.contains("\\")) { warn(); continue; }
                StringBuilder declarations = new StringBuilder();
                for (CSSDeclaration declaration : style.getAllDeclarations()) append(declarations, declaration, false);
                if (!declarations.isEmpty()) result.append(selector).append('{').append(declarations).append('}');
            } else if (rule instanceof CSSMediaRule media) {
                String query = String.join(",", media.getAllMediaQueries().stream().map(q -> q.getAsCSSString(SETTINGS, 0)).toList());
                if (query.matches("[A-Za-z0-9_\\s():.,/%+\\-]+")) result.append("@media ").append(query).append('{').append(rules(media, depth + 1)).append('}');
                else warn();
            } else warn();
        }
        return result.toString();
    }

    private void append(StringBuilder output, CSSDeclaration declaration, boolean svg) {
        String property = declaration.getProperty().toLowerCase(Locale.ROOT);
        if ((!PROPERTIES.contains(property) && !(property.matches("--[a-zA-Z0-9_-]{1,80}") && !svg))
                || !safeExpression(declaration.getExpression(), svg, 0)) { warn(); return; }
        String value = declaration.getExpression().getAsCSSString(SETTINGS, 0);
        if (value.indexOf('<') >= 0 || value.indexOf('>') >= 0 || value.indexOf('\\') >= 0 || value.indexOf('@') >= 0) { warn(); return; }
        if (property.equals("content")) context.warn("UNSUPPORTED_STRUCTURE", "CSS 產生的文字僅能在保留外觀模式呈現。");
        output.append(property).append(':').append(value);
        if (declaration.isImportant()) output.append("!important");
        output.append(';');
    }

    private boolean safeExpression(CSSExpression expression, boolean svg, int depth) {
        if (depth > 16) return false;
        for (var member : expression.getAllMembers()) {
            if (member instanceof CSSExpressionMemberTermURI uri) {
                if (!AnalysisContext.fragment(uri.getURIString())) return false;
            } else if (member instanceof CSSExpressionMemberFunction function) {
                String name = function.getFunctionName().toLowerCase(Locale.ROOT);
                if (!FUNCTIONS.contains(name) && !(name.equals("var") && !svg)) return false;
                if (!safeExpression(function.getExpression(), svg, depth + 1)) return false;
            } else if (member.getAsCSSString(SETTINGS, 0).toLowerCase(Locale.ROOT).contains("expression")) return false;
        }
        return true;
    }

    private boolean bounded(String source) {
        if (source.length() > 200_000 || source.indexOf('\0') >= 0 || source.contains("</")) { warn(); return false; }
        return true;
    }

    static String decode(String source) {
        Matcher matcher = ESCAPE.matcher(source);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String replacement;
            if (matcher.group(1) != null) {
                int codepoint = Integer.parseInt(matcher.group(1), 16);
                replacement = codepoint > 0 && Character.isValidCodePoint(codepoint) ? new String(Character.toChars(codepoint)) : "\ufffd";
            } else replacement = matcher.group(2);
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(result).toString();
    }

    private void warn() { context.warn("REMOTE_DEPENDENCY", "無法安全保留的 CSS 宣告或外部資源已移除。"); }
    private CSSReaderSettings readerSettings() {
        return new CSSReaderSettings().setCSSVersion(ECSSVersion.CSS30)
                .setCustomErrorHandler(new ThrowingCSSParseErrorHandler())
                .setCustomExceptionHandler(new DoNothingCSSParseExceptionCallback())
                .setInterpretErrorHandler(new DoNothingCSSInterpretErrorHandler());
    }
}
