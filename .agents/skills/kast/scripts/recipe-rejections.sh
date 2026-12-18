# shellcheck shell=sh
# Generated from packaging/internal/recipe/recipe-rejections.schema.json by packaging/internal/recipe/generate_recipe_rejections.py. Do not edit.
# Change the schema, then run `mise run generated --write recipe-rejections`.
#
# refuse REASON [VALUE...] prints the rejection that the schema defines for REASON and exits
# 64. It takes one VALUE for each property that is not a constant, in document order:
#   refuse ACCEPTED_COMPLETENESS_INVALID
#   refuse AMBIGUOUS_DECLARATION CANDIDATES
#   refuse CANDIDATE_MISSING
#   refuse COLLECT_REQUIRES_START
#   refuse COMPILER_GENERATED
#   refuse CONSTRUCTOR_SELECTION_INCOMPLETE
#   refuse CONTEXT_UNRECOGNIZED
#   refuse DECLARED_EFFECT_SET_IDS_INVALID
#   refuse EVIDENCE_CURSOR_STALLED
#   refuse EXACT_REF_UNAVAILABLE
#   refuse FIELD_UNKNOWN
#   refuse FLAG_NOT_A_RELATION_SCOPE
#   refuse FLAG_OWNED_BY_RECIPE
#   refuse FLOW_INVALID
#   refuse IMPACT_VIEW_CONFLICT
#   refuse LINE_UNAVAILABLE
#   refuse LOCATION_UNAVAILABLE
#   refuse MAX_DECLARATIONS_INVALID
#   refuse MAX_SITES_INVALID
#   refuse NAME_INVALID
#   refuse NAME_NOT_REPRESENTABLE
#   refuse NO_DECLARATION
#   refuse NO_DECLARATION_AT_LINE CANDIDATES
#   refuse OWNER_UNRECOGNIZED
#   refuse PACKAGE_NAME_INVALID
#   refuse PAGES_NOT_RETAINED
#   refuse PAGE_OUTPUT_UNSUPPORTED
#   refuse PAGE_UNREADABLE
#   refuse PATH_INDEX_INVALID
#   refuse PATH_NOT_REPRESENTABLE
#   refuse PATH_NOT_SHOWN PATH SHOWN
#   refuse REQUEST_TAKES_ONE_FILE
#   refuse SEED_INDEX_INVALID
#   refuse SELECTION_INCOMPLETE
#   refuse SELECTOR_FILE_UNAVAILABLE
#   refuse SIGNATURE_UNAVAILABLE
#   refuse SIGNATURE_UNRECOGNIZED
#   refuse SOURCE_LINE_UNREADABLE
#   refuse SUBJECT_INCOMPLETE
#   refuse SUBJECT_KIND_UNRECOGNIZED
#   refuse SUBJECT_NOT_OVERRIDABLE KIND
#   refuse TARGET_UNRECOGNIZED
#   refuse TEMPORARY_FILE_UNAVAILABLE
#   refuse TEXT_SEARCH_FAILED
#   refuse TOO_MANY_DECLARATIONS NAME TOTAL CANDIDATES
#   refuse VALUE_NOT_REPRESENTABLE
#   refuse WALK_BOUND_UNCONFIRMED
#   refuse WALK_DEPTH_INVALID
#   refuse WALK_DISPATCH_REQUIRES_CALLERS
#   refuse WALK_RELATION_INVALID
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
            printf '%s\n' '{"type":"recipe_rejected","reason":"ACCEPTED_COMPLETENESS_INVALID"}' ;;
        AMBIGUOUS_DECLARATION)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in '['*']') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"recipe_rejected","reason":"AMBIGUOUS_DECLARATION","candidates":' "$2" '}' ;;
        CANDIDATE_MISSING)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"CANDIDATE_MISSING"}' ;;
        COLLECT_REQUIRES_START)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"COLLECT_REQUIRES_START"}' ;;
        COMPILER_GENERATED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"COMPILER_GENERATED","explanation":"The name is a member the Kotlin compiler generates for a class declared in the selected file: componentN, copy, equals, hashCode or toString of a data class, or values, valueOf or entries of an enum class. The member exists, but it has no source declaration to select.","recovery":"Select the owning class instead: collect --name CLASS --file FILE --kind class, then call-sites --ref REF for the code that builds or receives it. For componentN, select the constructor property it returns with --name PROPERTY --kind property. Destructuring sites call componentN, so neither answer is proven to list them."}' ;;
        CONSTRUCTOR_SELECTION_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"CONSTRUCTOR_SELECTION_INCOMPLETE"}' ;;
        CONTEXT_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"CONTEXT_UNRECOGNIZED"}' ;;
        DECLARED_EFFECT_SET_IDS_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"DECLARED_EFFECT_SET_IDS_INVALID"}' ;;
        EVIDENCE_CURSOR_STALLED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"EVIDENCE_CURSOR_STALLED"}' ;;
        EXACT_REF_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"EXACT_REF_UNAVAILABLE"}' ;;
        FIELD_UNKNOWN)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"FIELD_UNKNOWN"}' ;;
        FLAG_NOT_A_RELATION_SCOPE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"FLAG_NOT_A_RELATION_SCOPE"}' ;;
        FLAG_OWNED_BY_RECIPE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"FLAG_OWNED_BY_RECIPE"}' ;;
        FLOW_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"FLOW_INVALID"}' ;;
        IMPACT_VIEW_CONFLICT)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"IMPACT_VIEW_CONFLICT","recovery":"Pass --path N to print one path, or --findings to print where the paths stop, not both."}' ;;
        LINE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"LINE_UNAVAILABLE"}' ;;
        LOCATION_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"LOCATION_UNAVAILABLE"}' ;;
        MAX_DECLARATIONS_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"MAX_DECLARATIONS_INVALID"}' ;;
        MAX_SITES_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"MAX_SITES_INVALID"}' ;;
        NAME_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"NAME_INVALID"}' ;;
        NAME_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"NAME_NOT_REPRESENTABLE"}' ;;
        NO_DECLARATION)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"NO_DECLARATION","recovery":"Check the declaration name or offset, the file, and the imported source sets. On older Kast builds that limit the default scope to main and test, use collect --name NAME --in FILE --source-set SET --fields name,signature,location. Use the matching ref with call-sites --ref REF and repeat --relation-source-set SET for each requested destination set."}' ;;
        NO_DECLARATION_AT_LINE)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in '['*']') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"recipe_rejected","reason":"NO_DECLARATION_AT_LINE","candidates":' "$2" '}' ;;
        OWNER_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"OWNER_UNRECOGNIZED"}' ;;
        PACKAGE_NAME_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PACKAGE_NAME_INVALID"}' ;;
        PAGES_NOT_RETAINED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PAGES_NOT_RETAINED"}' ;;
        PAGE_OUTPUT_UNSUPPORTED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PAGE_OUTPUT_UNSUPPORTED"}' ;;
        PAGE_UNREADABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PAGE_UNREADABLE"}' ;;
        PATH_INDEX_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PATH_INDEX_INVALID","recovery":"Pass --path N, where N counts the printed value paths from 1."}' ;;
        PATH_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"PATH_NOT_REPRESENTABLE"}' ;;
        PATH_NOT_SHOWN)
            [ "$#" -eq 3 ] || rejection_misuse
            case "$2" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$2" in *[!0-9]*) rejection_misuse ;; esac
            case "$3" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$3" in *[!0-9]*) rejection_misuse ;; esac
            printf '%s%s%s%s%s\n' '{"type":"recipe_rejected","reason":"PATH_NOT_SHOWN","path":' "$2" ',"shown":' "$3" ',"recovery":"Choose a path from 1 to the number shown. The other paths stay on the retained result that the reply names."}' ;;
        REQUEST_TAKES_ONE_FILE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"REQUEST_TAKES_ONE_FILE"}' ;;
        SEED_INDEX_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SEED_INDEX_INVALID"}' ;;
        SELECTION_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SELECTION_INCOMPLETE"}' ;;
        SELECTOR_FILE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SELECTOR_FILE_UNAVAILABLE"}' ;;
        SIGNATURE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SIGNATURE_UNAVAILABLE"}' ;;
        SIGNATURE_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SIGNATURE_UNRECOGNIZED"}' ;;
        SOURCE_LINE_UNREADABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SOURCE_LINE_UNREADABLE"}' ;;
        SUBJECT_INCOMPLETE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SUBJECT_INCOMPLETE"}' ;;
        SUBJECT_KIND_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"SUBJECT_KIND_UNRECOGNIZED"}' ;;
        SUBJECT_NOT_OVERRIDABLE)
            [ "$#" -eq 2 ] || rejection_misuse
            case "$2" in 'classlike'|'constructor'|'enum-entry'|'type-alias') ;; *) rejection_misuse ;; esac
            printf '%s%s%s\n' '{"type":"recipe_rejected","reason":"SUBJECT_NOT_OVERRIDABLE","kind":' "$(rejection_text "$2")" ',"recovery":"Select a function or a property. For a class, interface, object or type alias, select each member whose calls you need."}' ;;
        TARGET_UNRECOGNIZED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"TARGET_UNRECOGNIZED"}' ;;
        TEMPORARY_FILE_UNAVAILABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"TEMPORARY_FILE_UNAVAILABLE"}' ;;
        TEXT_SEARCH_FAILED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"TEXT_SEARCH_FAILED"}' ;;
        TOO_MANY_DECLARATIONS)
            [ "$#" -eq 4 ] || rejection_misuse
            [ -n "$2" ] || rejection_misuse
            case "$3" in 0|[1-9]|[1-9]*[0-9]) ;; *) rejection_misuse ;; esac; case "$3" in *[!0-9]*) rejection_misuse ;; esac
            case "$4" in '{'*'}') ;; *) rejection_misuse ;; esac
            printf '%s%s%s%s%s%s%s\n' '{"type":"recipe_rejected","reason":"TOO_MANY_DECLARATIONS","name":' "$(rejection_text "$2")" ',"total":' "$3" ',"candidates":' "$4" ',"recovery":"Select with --in DIR or --kind KIND, or raise --max-declarations N."}' ;;
        VALUE_NOT_REPRESENTABLE)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"VALUE_NOT_REPRESENTABLE"}' ;;
        WALK_BOUND_UNCONFIRMED)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"WALK_BOUND_UNCONFIRMED"}' ;;
        WALK_DEPTH_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"WALK_DEPTH_INVALID","recovery":"Pass --depth N with N from 1 to 1000. N bounds the walk: no declaration more than N hops away is read."}' ;;
        WALK_DISPATCH_REQUIRES_CALLERS)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"WALK_DISPATCH_REQUIRES_CALLERS"}' ;;
        WALK_RELATION_INVALID)
            [ "$#" -eq 1 ] || rejection_misuse
            printf '%s\n' '{"type":"recipe_rejected","reason":"WALK_RELATION_INVALID","recovery":"Pass --relation callers, callees, references, overrides or supers."}' ;;
        *) rejection_misuse ;;
    esac
    exit 64
}
