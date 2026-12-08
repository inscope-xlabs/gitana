package com.inscopexlabs.gitana.bbranch.v31.schema

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue

/**
 * One problem that an instance has against a schema.
 *
 * @property path the location of the problem, written as a pointer into the instance.
 * @property message what is wrong.
 */
data class SchemaViolation(val path: String, val message: String) {
    override fun toString(): String = "$path: $message"
}

/**
 * A JSON Schema (Draft 2020-12) validator for the subset that the POC v3.1 schemas use.
 *
 * The validator is deliberately small and deliberately closed. It implements the keywords
 * that the four normative schemas of docs/build-branch/v3.1/schemas actually use: type,
 * properties, required, additionalProperties, items, minItems, maxItems, uniqueItems,
 * contains, minLength, maxLength, pattern, minimum, maximum, enum, const, allOf, anyOf,
 * not, if/then/else and local references. A keyword that this validator does not implement
 * is a violation, never a silent pass: a schema that grows a keyword fails closed instead
 * of quietly losing a check.
 */
class CompiledSchema private constructor(private val root: JsonValue.Obj) {

    /**
     * Checks an instance against the schema.
     *
     * @return the violations of the instance; an empty list means that the instance is valid.
     */
    fun validate(instance: JsonValue): List<SchemaViolation> {
        val violations = mutableListOf<SchemaViolation>()
        check(instance, root, "", violations)
        return violations
    }

    private fun check(
        instance: JsonValue,
        schema: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        when (schema) {
            is JsonValue.Bool ->
                if (!schema.value) {
                    violations += SchemaViolation(path, "no value is allowed here")
                }

            is JsonValue.Obj -> checkObject(instance, schema, path, violations)

            else -> violations += SchemaViolation(path, "the schema is not a document")
        }
    }

    private fun checkObject(
        instance: JsonValue,
        schema: JsonValue.Obj,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val reference = schema.fields["\$ref"]
        if (reference != null) {
            val target = resolve(reference)
            if (target == null) {
                violations += SchemaViolation(path, "the schema reference cannot be resolved")
            } else {
                check(instance, target, path, violations)
            }
            // A reference is the whole schema in Draft 2020-12; its siblings are annotations.
            return
        }

        for ((keyword, value) in schema.fields) {
            when (keyword) {
                "type" -> checkType(instance, value, path, violations)
                "const" -> if (!sameValue(instance, value)) {
                    violations += SchemaViolation(path, "the value is not the required constant")
                }

                "enum" -> if (value is JsonValue.Arr && value.items.none { sameValue(instance, it) }) {
                    violations += SchemaViolation(path, "the value is not one of the allowed values")
                }

                "properties" -> checkProperties(instance, value, path, violations)
                "required" -> checkRequired(instance, value, path, violations)
                "additionalProperties" -> checkAdditional(instance, schema, value, path, violations)
                "items" -> checkItems(instance, value, path, violations)
                "minItems" -> checkMinItems(instance, value, path, violations)
                "maxItems" -> checkMaxItems(instance, value, path, violations)
                "uniqueItems" -> checkUniqueItems(instance, value, path, violations)
                "contains" -> checkContains(instance, value, path, violations)
                "minLength" -> checkMinLength(instance, value, path, violations)
                "maxLength" -> checkMaxLength(instance, value, path, violations)
                "pattern" -> checkPattern(instance, value, path, violations)
                "minimum" -> checkMinimum(instance, value, path, violations)
                "maximum" -> checkMaximum(instance, value, path, violations)
                "allOf" -> checkAllOf(instance, value, path, violations)
                "anyOf" -> checkAnyOf(instance, value, path, violations)
                "not" -> checkNot(instance, value, path, violations)
                "if" -> checkConditional(instance, schema, path, violations)
                // The branches of a condition are applied by the condition itself.
                "then", "else" -> Unit
                "title", "description", "\$schema", "\$id", "\$comment", "\$defs", "examples",
                "default", "deprecated", "readOnly", "writeOnly",
                -> Unit

                else -> violations += SchemaViolation(
                    path,
                    "the schema uses the keyword '" + keyword + "', which this validator does not implement",
                )
            }
        }
    }

    private fun checkType(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val allowed = when (value) {
            is JsonValue.Text -> listOf(value.value)
            is JsonValue.Arr -> value.items.mapNotNull { (it as? JsonValue.Text)?.value }
            else -> {
                violations += SchemaViolation(path, "the type keyword is malformed")
                return
            }
        }
        if (allowed.none { typeMatches(instance, it) }) {
            violations += SchemaViolation(path, "the value is not of the type " + allowed.joinToString(", "))
        }
    }

    private fun typeMatches(instance: JsonValue, type: String): Boolean = when (type) {
        "object" -> instance is JsonValue.Obj
        "array" -> instance is JsonValue.Arr
        "string" -> instance is JsonValue.Text
        "boolean" -> instance is JsonValue.Bool
        "null" -> instance is JsonValue.Null
        "integer" -> instance is JsonValue.Num && INTEGER.matches(instance.literal)
        "number" -> instance is JsonValue.Num
        else -> false
    }

    private fun checkProperties(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        if (value !is JsonValue.Obj) {
            violations += SchemaViolation(path, "the properties keyword is malformed")
            return
        }
        val fields = (instance as? JsonValue.Obj)?.fields ?: return
        for ((name, subschema) in value.fields) {
            val property = fields[name] ?: continue
            check(property, subschema, path + "/" + name, violations)
        }
    }

    private fun checkRequired(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val names = (value as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Text)?.value }
            ?: return
        val fields = (instance as? JsonValue.Obj)?.fields
        if (fields == null) {
            if (names.isNotEmpty()) {
                violations += SchemaViolation(path, "the value is not an object")
            }
            return
        }
        for (name in names) {
            if (!fields.containsKey(name)) {
                violations += SchemaViolation(path, "the required field '" + name + "' is missing")
            }
        }
    }

    private fun checkAdditional(
        instance: JsonValue,
        schema: JsonValue.Obj,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val fields = (instance as? JsonValue.Obj)?.fields ?: return
        val declared = (schema.fields["properties"] as? JsonValue.Obj)?.fields?.keys ?: emptySet()
        for ((name, property) in fields) {
            if (declared.contains(name)) {
                continue
            }
            when (value) {
                is JsonValue.Bool ->
                    if (!value.value) {
                        violations += SchemaViolation(path + "/" + name, "the field is not allowed here")
                    }

                is JsonValue.Obj -> check(property, value, path + "/" + name, violations)
                else -> violations += SchemaViolation(path + "/" + name, "the field is not allowed here")
            }
        }
    }

    private fun checkItems(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val items = (instance as? JsonValue.Arr)?.items ?: return
        items.forEachIndexed { index, item -> check(item, value, path + "/" + index, violations) }
    }

    private fun checkMinItems(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val minimum = (value as? JsonValue.Num)?.literal?.toIntOrNull() ?: return
        val size = (instance as? JsonValue.Arr)?.items?.size ?: return
        if (size < minimum) {
            violations += SchemaViolation(path, "the array holds " + size + " items but at least " + minimum + " are required")
        }
    }

    private fun checkMaxItems(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val maximum = (value as? JsonValue.Num)?.literal?.toIntOrNull() ?: return
        val size = (instance as? JsonValue.Arr)?.items?.size ?: return
        if (size > maximum) {
            violations += SchemaViolation(path, "the array holds " + size + " items but at most " + maximum + " are allowed")
        }
    }

    private fun checkUniqueItems(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        if ((value as? JsonValue.Bool)?.value != true) {
            return
        }
        val items = (instance as? JsonValue.Arr)?.items ?: return
        val seen = mutableSetOf<String>()
        items.forEachIndexed { index, item ->
            if (!seen.add(Json.write(item))) {
                violations += SchemaViolation(path + "/" + index, "the item appears more than once")
            }
        }
    }

    private fun checkContains(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val items = (instance as? JsonValue.Arr)?.items ?: return
        if (items.none { item -> validateAgainst(item, value).isEmpty() }) {
            violations += SchemaViolation(path, "no item matches the required shape")
        }
    }

    private fun checkMinLength(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val minimum = (value as? JsonValue.Num)?.literal?.toIntOrNull() ?: return
        val text = (instance as? JsonValue.Text)?.value ?: return
        if (text.length < minimum) {
            violations += SchemaViolation(path, "the text is shorter than " + minimum + " characters")
        }
    }

    private fun checkMaxLength(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val maximum = (value as? JsonValue.Num)?.literal?.toIntOrNull() ?: return
        val text = (instance as? JsonValue.Text)?.value ?: return
        if (text.length > maximum) {
            violations += SchemaViolation(path, "the text is longer than " + maximum + " characters")
        }
    }

    private fun checkPattern(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val pattern = (value as? JsonValue.Text)?.value ?: return
        val text = (instance as? JsonValue.Text)?.value ?: return
        if (!Regex(pattern).containsMatchIn(text)) {
            violations += SchemaViolation(path, "the text does not match the required pattern")
        }
    }

    private fun checkMinimum(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val bound = (value as? JsonValue.Num)?.literal?.toDoubleOrNull() ?: return
        val number = (instance as? JsonValue.Num)?.literal?.toDoubleOrNull() ?: return
        if (number < bound) {
            violations += SchemaViolation(path, "the number is smaller than the allowed minimum")
        }
    }

    private fun checkMaximum(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val bound = (value as? JsonValue.Num)?.literal?.toDoubleOrNull() ?: return
        val number = (instance as? JsonValue.Num)?.literal?.toDoubleOrNull() ?: return
        if (number > bound) {
            violations += SchemaViolation(path, "the number is larger than the allowed maximum")
        }
    }

    private fun checkAllOf(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val subschemas = (value as? JsonValue.Arr)?.items ?: return
        subschemas.forEachIndexed { index, subschema ->
            check(instance, subschema, path + "/allOf/" + index, violations)
        }
    }

    private fun checkAnyOf(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val subschemas = (value as? JsonValue.Arr)?.items ?: return
        if (subschemas.none { validateAgainst(instance, it).isEmpty() }) {
            violations += SchemaViolation(path, "the value matches none of the allowed shapes")
        }
    }

    private fun checkNot(
        instance: JsonValue,
        value: JsonValue,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        if (validateAgainst(instance, value).isEmpty()) {
            violations += SchemaViolation(path, "the value matches a shape that is forbidden here")
        }
    }

    private fun checkConditional(
        instance: JsonValue,
        schema: JsonValue.Obj,
        path: String,
        violations: MutableList<SchemaViolation>,
    ) {
        val condition = schema.fields["if"] ?: return
        val matched = validateAgainst(instance, condition).isEmpty()
        val branch = if (matched) schema.fields["then"] else schema.fields["else"]
        if (branch != null) {
            check(instance, branch, path, violations)
        }
    }

    /** Validates an instance against a subschema and returns the violations of that check. */
    private fun validateAgainst(instance: JsonValue, schema: JsonValue): List<SchemaViolation> {
        val violations = mutableListOf<SchemaViolation>()
        check(instance, schema, "", violations)
        return violations
    }

    /** Resolves a local reference such as #/$defs/taskId against the root of the schema. */
    private fun resolve(reference: JsonValue): JsonValue? {
        val pointer = (reference as? JsonValue.Text)?.value ?: return null
        if (!pointer.startsWith("#")) {
            return null
        }
        var current: JsonValue = root
        val tokens = pointer.removePrefix("#").trimStart('/').split('/').filter { it.isNotEmpty() }
        for (token in tokens) {
            val name = token.replace("~1", "/").replace("~0", "~")
            current = when (current) {
                is JsonValue.Obj -> current.fields[name] ?: return null
                is JsonValue.Arr -> {
                    val index = name.toIntOrNull() ?: return null
                    current.items.getOrNull(index) ?: return null
                }

                else -> return null
            }
        }
        return current
    }

    /** Compares two values by their canonical form. */
    private fun sameValue(left: JsonValue, right: JsonValue): Boolean =
        Json.write(left) == Json.write(right)

    companion object {
        /** The pattern of a canonical integer. */
        private val INTEGER = Regex("^-?(0|[1-9][0-9]*)\$")

        /**
         * Compiles a schema document.
         *
         * @param text the schema as JSON.
         * @throws IllegalArgumentException when the document is not a JSON object.
         */
        fun compile(text: String): CompiledSchema {
            val parsed = Json.parse(text)
            val root = parsed as? JsonValue.Obj
                ?: throw IllegalArgumentException("A schema must be a JSON object.")
            return CompiledSchema(root)
        }
    }
}
