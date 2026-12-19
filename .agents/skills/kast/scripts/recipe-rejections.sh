# shellcheck shell=sh
# Generated from packaging/internal/recipe/recipe-rejections.schema.json by packaging/internal/recipe/generate_recipe_rejections.py. Do not edit.
# Change the schema, then run `mise run generated --write recipe-rejections`.
#
# refuse REASON [VALUE...] prints the rejection that the schema defines for REASON and exits 2
# for invalid arguments or 64 for a valid request that the recipe cannot answer, as each line
# below states. It takes one VALUE for each property that is not a constant, in document order:
#   refuse ACCEPTED_COMPLETENESS_INVALID  (exit 2)
#   refuse AMBIGUOUS_DECLARATION CANDIDATES  (exit 64)
#   refuse CANDIDATE_MISSING  (exit 64)
#   refuse COLLECT_REQUIRES_START  (exit 64)
#   refuse COMPILER_GENERATED  (exit 64)
#   refuse CONSTRUCTOR_SELECTION_INCOMPLETE  (exit 64)
#   refuse CONTEXT_UNRECOGNIZED  (exit 64)
#   refuse DECLARED_EFFECT_SET_IDS_INVALID  (exit 2)
#   refuse EVIDENCE_CURSOR_STALLED  (exit 64)
#   refuse EXACT_REF_UNAVAILABLE  (exit 64)
#   refuse FIELD_UNKNOWN  (exit 2)
#   refuse FLAG_NOT_A_RELATION_SCOPE  (exit 2)
#   refuse FLAG_OWNED_BY_RECIPE  (exit 2)
#   refuse FLOW_INVALID  (exit 2)
#   refuse GENERATED_INVALID  (exit 2)
#   refuse IMPACT_VIEW_CONFLICT  (exit 2)
#   refuse LINE_UNAVAILABLE  (exit 64)
#   refuse LOCATION_UNAVAILABLE  (exit 64)
#   refuse MAX_DECLARATIONS_INVALID  (exit 2)
#   refuse MAX_USES_INVALID  (exit 2)
#   refuse NAME_INVALID  (exit 2)
#   refuse NAME_NOT_REPRESENTABLE  (exit 64)
#   refuse NO_DECLARATION  (exit 64)
#   refuse NO_DECLARATION_AT_LINE CANDIDATES  (exit 64)
#   refuse OWNER_UNRECOGNIZED  (exit 64)
#   refuse PACKAGE_NAME_INVALID  (exit 2)
#   refuse PAGES_NOT_RETAINED  (exit 64)
#   refuse PAGE_OUTPUT_UNSUPPORTED  (exit 64)
#   refuse PAGE_UNREADABLE  (exit 64)
#   refuse PATH_INDEX_INVALID  (exit 2)
#   refuse PATH_NOT_REPRESENTABLE  (exit 64)
#   refuse PATH_NOT_SHOWN PATH SHOWN  (exit 64)
#   refuse REQUEST_TAKES_ONE_FILE  (exit 2)
#   refuse SEED_INDEX_INVALID  (exit 2)
#   refuse SELECTION_INCOMPLETE  (exit 64)
#   refuse SELECTOR_FILE_UNAVAILABLE  (exit 64)
#   refuse SIGNATURE_UNAVAILABLE  (exit 64)
#   refuse SIGNATURE_UNRECOGNIZED  (exit 64)
#   refuse SOURCES_INVALID  (exit 2)
#   refuse SOURCE_LINE_UNREADABLE  (exit 64)
#   refuse SUBJECT_INCOMPLETE  (exit 64)
#   refuse SUBJECT_KIND_UNRECOGNIZED  (exit 64)
#   refuse SUBJECT_NOT_OVERRIDABLE KIND  (exit 64)
#   refuse TARGET_UNRECOGNIZED  (exit 64)
#   refuse TEMPORARY_FILE_UNAVAILABLE  (exit 64)
#   refuse TEXT_SEARCH_FAILED  (exit 64)
#   refuse TOO_MANY_DECLARATIONS NAME TOTAL CANDIDATES  (exit 64)
#   refuse VALUE_NOT_REPRESENTABLE  (exit 2)
#   refuse WALK_BOUND_UNCONFIRMED  (exit 64)
#   refuse WALK_DEPTH_INVALID  (exit 2)
#   refuse WALK_DISPATCH_REQUIRES_CALLERS  (exit 2)
#   refuse WALK_RELATION_INVALID  (exit 2)
# A call with an unknown reason, or with a value that its property does not admit, is a defect
# in the recipe. It prints nothing on stdout, names the call on stderr and exits 70.

# VALUE as a JSON string. A quote, a backslash and each control character are escaped as
# Python's JSON encoder escapes them. Every other byte stays as it is, so VALUE must be UTF-8.
rejection_text() {
    REJECTION_TEXT=$1 LC_ALL=C awk 'BEGIN {
        for (i = 1; i < 32; i++) code[sprintf("%c", i)] = sprintf("\\u%04x", i)
        code["\b"] = "\\b"; code["\f"] = "\\f"; code["\n"] = "\\n"
        code["\r"] = "\\r"; code["\t"] = "\\t"; code["\""] = "\\\""; code["\\"] = "\\\\"
        text = ENVIRON["REJECTION_TEXT"]; out = "\""
        for (i = 1; i <= length(text); i++) {
            c = substr(text, i, 1); out = out ((c in code) ? code[c] : c)
        }
        printf "%s\"", out
    }'
}

rejection_misuse() {
    printf 'kast-recipe: defect: refuse %s does not match recipe-rejections.schema.json\n' \
        "$rejection_call" >&2
    exit 70
}

refuse() {
    rejection_call="$*"
    case "${1:-}" in
        ACCEPTED_COMPLETENESS_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"ACCEPTED_COMPLETENESS_INVALID"}'
            exit 2 ;;
        AMBIGUOUS_DECLARATION)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in '['*']') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"RECIPE_REJECTED","reason":"AMBIGUOUS_DECLARATION","candidates":' "$2" '}'
            exit 64 ;;
        CANDIDATE_MISSING)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"CANDIDATE_MISSING"}'
            exit 64 ;;
        COLLECT_REQUIRES_START)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"COLLECT_REQUIRES_START"}'
            exit 64 ;;
        COMPILER_GENERATED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"COMPILER_GENERATED","explanation":"The name is a member the Kotlin compiler generates for a class declared in the selected file: componentN, copy, equals, hashCode or toString of a data class, or values, valueOf or entries of an enum class. The member exists, but it has no source declaration to select.","recovery":"Select the owning class instead: collect --name CLASS --file FILE --kind class, then uses --ref REF for the code that builds or receives it. For componentN, select the constructor property it returns with --name PROPERTY --kind property. Destructuring sites call componentN, so neither answer is proven to list them."}'
            exit 64 ;;
        CONSTRUCTOR_SELECTION_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"CONSTRUCTOR_SELECTION_INCOMPLETE"}'
            exit 64 ;;
        CONTEXT_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"CONTEXT_UNRECOGNIZED"}'
            exit 64 ;;
        DECLARED_EFFECT_SET_IDS_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"DECLARED_EFFECT_SET_IDS_INVALID"}'
            exit 2 ;;
        EVIDENCE_CURSOR_STALLED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"EVIDENCE_CURSOR_STALLED"}'
            exit 64 ;;
        EXACT_REF_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"EXACT_REF_UNAVAILABLE"}'
            exit 64 ;;
        FIELD_UNKNOWN)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"FIELD_UNKNOWN"}'
            exit 2 ;;
        FLAG_NOT_A_RELATION_SCOPE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"FLAG_NOT_A_RELATION_SCOPE"}'
            exit 2 ;;
        FLAG_OWNED_BY_RECIPE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"FLAG_OWNED_BY_RECIPE"}'
            exit 2 ;;
        FLOW_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"FLOW_INVALID"}'
            exit 2 ;;
        GENERATED_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"GENERATED_INVALID"}'
            exit 2 ;;
        IMPACT_VIEW_CONFLICT)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"IMPACT_VIEW_CONFLICT","recovery":"Pass --path N to print one path, or --findings to print where the paths stop, not both."}'
            exit 2 ;;
        LINE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"LINE_UNAVAILABLE"}'
            exit 64 ;;
        LOCATION_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"LOCATION_UNAVAILABLE"}'
            exit 64 ;;
        MAX_DECLARATIONS_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"MAX_DECLARATIONS_INVALID"}'
            exit 2 ;;
        MAX_USES_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"MAX_USES_INVALID"}'
            exit 2 ;;
        NAME_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"NAME_INVALID"}'
            exit 2 ;;
        NAME_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"NAME_NOT_REPRESENTABLE"}'
            exit 64 ;;
        NO_DECLARATION)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"NO_DECLARATION","recovery":"Check the declaration name or offset, the file, and the imported source sets. On older Kast builds that limit the default scope to main and test, use collect --name NAME --in FILE --source-set SET --fields name,signature,location. Use the matching ref with uses --ref REF and repeat --relation-source-set SET for each requested destination set."}'
            exit 64 ;;
        NO_DECLARATION_AT_LINE)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in '['*']') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"RECIPE_REJECTED","reason":"NO_DECLARATION_AT_LINE","candidates":' "$2" '}'
            exit 64 ;;
        OWNER_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"OWNER_UNRECOGNIZED"}'
            exit 64 ;;
        PACKAGE_NAME_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PACKAGE_NAME_INVALID"}'
            exit 2 ;;
        PAGES_NOT_RETAINED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PAGES_NOT_RETAINED"}'
            exit 64 ;;
        PAGE_OUTPUT_UNSUPPORTED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PAGE_OUTPUT_UNSUPPORTED"}'
            exit 64 ;;
        PAGE_UNREADABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PAGE_UNREADABLE"}'
            exit 64 ;;
        PATH_INDEX_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PATH_INDEX_INVALID","recovery":"Pass --path N, where N counts the printed value paths from 1."}'
            exit 2 ;;
        PATH_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"PATH_NOT_REPRESENTABLE"}'
            exit 64 ;;
        PATH_NOT_SHOWN)
            [ "$#" -eq 3 ] || rejection_misuse
            case "$2" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$2" in *[!0-9]*) rejection_misuse ;; esac
            case "$3" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$3" in *[!0-9]*) rejection_misuse ;; esac
            printf '%s%s%s%s%s\n' '{"type":"RECIPE_REJECTED","reason":"PATH_NOT_SHOWN","path":' "$2" ',"shown":' "$3" ',"recovery":"Choose a path from 1 to the number shown. The other paths stay on the retained result that the reply names."}'
            exit 64 ;;
        REQUEST_TAKES_ONE_FILE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"REQUEST_TAKES_ONE_FILE"}'
            exit 2 ;;
        SEED_INDEX_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SEED_INDEX_INVALID"}'
            exit 2 ;;
        SELECTION_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SELECTION_INCOMPLETE"}'
            exit 64 ;;
        SELECTOR_FILE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SELECTOR_FILE_UNAVAILABLE"}'
            exit 64 ;;
        SIGNATURE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SIGNATURE_UNAVAILABLE"}'
            exit 64 ;;
        SIGNATURE_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SIGNATURE_UNRECOGNIZED"}'
            exit 64 ;;
        SOURCES_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SOURCES_INVALID"}'
            exit 2 ;;
        SOURCE_LINE_UNREADABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SOURCE_LINE_UNREADABLE"}'
            exit 64 ;;
        SUBJECT_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SUBJECT_INCOMPLETE"}'
            exit 64 ;;
        SUBJECT_KIND_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"SUBJECT_KIND_UNRECOGNIZED"}'
            exit 64 ;;
        SUBJECT_NOT_OVERRIDABLE)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in 'CLASSLIKE'|'CONSTRUCTOR'|'ENUM_ENTRY'|'TYPE_ALIAS') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"RECIPE_REJECTED","reason":"SUBJECT_NOT_OVERRIDABLE","kind":' "$(rejection_text "$2")" ',"recovery":"Select a function or a property. For a class, interface, object or type alias, select each member whose calls you need."}'
            exit 64 ;;
        TARGET_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"TARGET_UNRECOGNIZED"}'
            exit 64 ;;
        TEMPORARY_FILE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"TEMPORARY_FILE_UNAVAILABLE"}'
            exit 64 ;;
        TEXT_SEARCH_FAILED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"TEXT_SEARCH_FAILED"}'
            exit 64 ;;
        TOO_MANY_DECLARATIONS)
            [ "$#" -eq 4 ] || rejection_misuse
            [ -n "$2" ] || rejection_misuse
            case "$3" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$3" in *[!0-9]*) rejection_misuse ;; esac
            case "$4" in '{'*'}') ;; *) rejection_misuse ;; esac
            printf '%s%s%s%s%s%s%s\n' '{"type":"RECIPE_REJECTED","reason":"TOO_MANY_DECLARATIONS","name":' "$(rejection_text "$2")" ',"total":' "$3" ',"candidates":' "$4" ',"recovery":"Select with --in DIR or --kind KIND, or raise --max-declarations N."}'
            exit 64 ;;
        VALUE_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"VALUE_NOT_REPRESENTABLE"}'
            exit 2 ;;
        WALK_BOUND_UNCONFIRMED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"WALK_BOUND_UNCONFIRMED"}'
            exit 64 ;;
        WALK_DEPTH_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"WALK_DEPTH_INVALID","recovery":"Pass --depth N with N from 1 to 1000. N bounds the walk: no declaration more than N hops away is read."}'
            exit 2 ;;
        WALK_DISPATCH_REQUIRES_CALLERS)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"WALK_DISPATCH_REQUIRES_CALLERS"}'
            exit 2 ;;
        WALK_RELATION_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"RECIPE_REJECTED","reason":"WALK_RELATION_INVALID","recovery":"Pass --relation callers, callees, references, overrides or supers."}'
            exit 2 ;;
        *) rejection_misuse ;;
    esac
}
