package io.github.amichne.kast.protocol.contract

@Suppress("CyclomaticComplexMethod") // One total sentence for each finite reason.
internal fun ChangePlanRejection.sentence(): String =
    when (this) {
        ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT -> "Kast supports only add-declaration and replace-body edits."
        ChangePlanRejection.WORKSPACE_NOT_READY -> "The workspace is not ready to plan an edit."
        ChangePlanRejection.EXACT_SYMBOL_REQUIRED ->
            "The target reference does not name a declaration in the current source. $FIND_AGAIN"
        ChangePlanRejection.EDITABLE_TARGET_REQUIRED ->
            "The target is not in one authored source root of this workspace."
        ChangePlanRejection.RELATION_READ_REQUIRED -> "Kast could not read all uses of the target."
        ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE -> "Kast could not follow all uses of the target."
        ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED -> "Kast could not check the target file for compiler errors."
        ChangePlanRejection.RECOVERY_REQUIRED -> "Kast could not store the edit plan that recovery needs."
        ChangePlanRejection.INTENT_REJECTED -> "Kast could not plan the edit from its evidence."
        ChangePlanRejection.FUNCTION_TARGET_REQUIRED -> "The target of replace-body must be a function."
        ChangePlanRejection.BLOCK_BODY_REQUIRED ->
            "The target function has an expression body (= …). replace-body replaces only a block body in braces."
        ChangePlanRejection.FUNCTION_BODY_ABSENT -> "The target function has no body."
        ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED -> "replace-body does not support inline functions."
        ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED ->
            "replace-body does not support a function that declares a contract."
        ChangePlanRejection.BODY_SYNTAX_REJECTED ->
            "The new body is not one complete Kotlin block. " +
                "It must start with { and end with }, have LF line endings and declare no contract."
        ChangePlanRejection.DECLARATION_SYNTAX_REJECTED ->
            "The new text is not one complete Kotlin class, object, function, property or type alias."
        ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED ->
            "The target is a member or a local declaration. add-declaration needs a top-level target. " +
                "To add a member, target its top-level class or object."
        ChangePlanRejection.CLASS_BODY_REQUIRED -> "The target class has no body in braces to hold the new declaration."
        ChangePlanRejection.KOTLIN_TARGET_REQUIRED -> "The target is not in a Kotlin file."
        ChangePlanRejection.GENERATED_TARGET -> "The target is in a generated source root."
        ChangePlanRejection.TARGET_UNAVAILABLE ->
            "The target declaration is no longer at its recorded position. $FIND_AGAIN"
        ChangePlanRejection.TARGET_READ_ONLY -> "The target file is read-only."
        ChangePlanRejection.WORKSPACE_CHANGED -> "The workspace changed while Kast planned the edit. $FIND_AGAIN"
        ChangePlanRejection.SOURCE_CHANGED -> "The target file changed while Kast planned the edit. $FIND_AGAIN"
        ChangePlanRejection.COMPILER_UNAVAILABLE -> "The compiler could not analyze the target or the new text."
    }

internal fun ChangePlanRejection.nextAction(): ChangeNextAction =
    when (this) {
        ChangePlanRejection.EXACT_SYMBOL_REQUIRED,
        ChangePlanRejection.TARGET_UNAVAILABLE,
        ChangePlanRejection.WORKSPACE_CHANGED,
        ChangePlanRejection.SOURCE_CHANGED -> ChangeNextAction.FIND_TARGET_AGAIN
        ChangePlanRejection.BODY_SYNTAX_REJECTED,
        ChangePlanRejection.DECLARATION_SYNTAX_REJECTED -> ChangeNextAction.CORRECT_EDIT
        ChangePlanRejection.FUNCTION_TARGET_REQUIRED,
        ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED -> ChangeNextAction.CHOOSE_ANOTHER_TARGET
        ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT,
        ChangePlanRejection.EDITABLE_TARGET_REQUIRED,
        ChangePlanRejection.RELATION_READ_REQUIRED,
        ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE,
        ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED,
        ChangePlanRejection.INTENT_REJECTED,
        ChangePlanRejection.BLOCK_BODY_REQUIRED,
        ChangePlanRejection.FUNCTION_BODY_ABSENT,
        ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED,
        ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED,
        ChangePlanRejection.CLASS_BODY_REQUIRED,
        ChangePlanRejection.KOTLIN_TARGET_REQUIRED,
        ChangePlanRejection.GENERATED_TARGET -> ChangeNextAction.USE_ANOTHER_EDIT_TOOL
        ChangePlanRejection.TARGET_READ_ONLY -> ChangeNextAction.MAKE_SOURCE_WRITABLE
        ChangePlanRejection.WORKSPACE_NOT_READY,
        ChangePlanRejection.COMPILER_UNAVAILABLE -> ChangeNextAction.CHECK_WORKSPACE_STATUS
        ChangePlanRejection.RECOVERY_REQUIRED -> ChangeNextAction.REPORT_FAILURE
    }
