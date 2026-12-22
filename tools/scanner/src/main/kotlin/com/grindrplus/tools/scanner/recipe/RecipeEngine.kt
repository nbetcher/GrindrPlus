package com.grindrplus.tools.scanner.recipe

import com.grindrplus.tools.scanner.dex.ClassInfo
import com.grindrplus.tools.scanner.dex.DexIndex
import com.grindrplus.tools.scanner.dex.FieldInfo
import com.grindrplus.tools.scanner.dex.MethodInfo
import com.grindrplus.tools.scanner.dex.callKey
import com.grindrplus.tools.scanner.fingerprint.Fingerprint
import com.grindrplus.tools.scanner.fingerprint.FingerprintMaker
import com.grindrplus.tools.scanner.fingerprint.Fingerprints
import com.grindrplus.tools.scanner.fingerprint.Score
import com.grindrplus.tools.scanner.fingerprint.describeShapeChange
import com.grindrplus.tools.scanner.fingerprint.items
import com.grindrplus.tools.scanner.fingerprint.itemsWithoutShape
import com.grindrplus.tools.scanner.io.Catalog
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.io.Pin
import com.grindrplus.tools.scanner.io.ResolvedEntry
import java.util.ArrayDeque
import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet

/**
 * The outcome of one run. [entries] holds catalog keys only (what goes into the table). Helper anchors are
 * in [anchors]. [recipeMisses] has, for every key a recipe did not find (catalog keys and anchors), a plain reason.
 * [events] are things a person should look at (conflicts, names found by similarity), sorted by key.
 * [partlyChecked] lists keys a pin resolved although no class or method is linked to them, so only the checks that
 * need no link ran.
 */
data class EngineResult(
    val entries: SortedMap<String, ResolvedEntry>,
    val fingerprints: Fingerprints,
    val events: List<String>,
    val recipeMisses: SortedMap<String, String> = TreeMap(),
    val anchors: SortedMap<String, ResolvedEntry> = TreeMap(),
    val partlyChecked: SortedSet<String> = TreeSet(),
)

/**
 * Finds every key's name in one app. Keys are handled in dependency order (a key after the keys its recipe links
 * to). For each key: a pin first (`manual`, still checked; a pin that fails a check leaves the key unresolved);
 * otherwise its recipe (`recipe`, only on exactly one match); otherwise the closest look-alike of its earlier
 * fingerprint (`fingerprint`, only with a clear lead). Nothing is ever picked by order: a tie is unresolved.
 */
class RecipeEngine(
    private val index: DexIndex,
    recipes: List<Recipe>,
    pins: List<Pin>,
    private val previous: Fingerprints?,
) {
    private val recipeByKey: SortedMap<String, Recipe> = recipesByKey(recipes)
    private val pinByKey: SortedMap<String, Pin> = pinsByKey(pins)
    private val maker = FingerprintMaker()

    /**
     * Resolves every catalog key and helper anchor, or with [onlyKeys] just those keys and the keys they link to.
     * Bad recipes, pins or keys (unknown key, wrong kind, a loop between recipes) throw [IllegalArgumentException].
     */
    fun run(catalog: List<CatalogKey>, onlyKeys: Set<String>? = null): EngineResult {
        val space = KeySpace(catalog, recipeByKey, pinByKey)
        val wanted = space.closure(onlyKeys)
        val state = RunState(space)
        for (key in space.order) if (key in wanted) state.resolve(key)
        return state.result()
    }

    companion object {
        /** Catalog hints starting with this mark keys only a person can set (from pins). */
        const val PIN_ONLY_PREFIX = Catalog.PIN_ONLY_PREFIX

        /** A look-alike needs at least this similarity ... */
        const val ACCEPT_PERCENT = 80

        /** ... and must lead the next one by at least this many points. */
        const val MARGIN_PERCENT = 15

        /** Look-alikes below this can never block a winner, so they are not reported. */
        const val FLOOR_PERCENT = ACCEPT_PERCENT - MARGIN_PERCENT

        const val PIN_ONLY_NOTE = "A person must set this name"

        /** Checks recipes, pins and [onlyKeys] against the catalog without reading any app code. */
        fun validate(recipes: List<Recipe>, pins: List<Pin>, catalog: List<CatalogKey>, onlyKeys: Set<String>? = null) {
            KeySpace(catalog, recipesByKey(recipes), pinsByKey(pins)).closure(onlyKeys)
        }

        private fun recipesByKey(recipes: List<Recipe>): SortedMap<String, Recipe> {
            val out = TreeMap<String, Recipe>()
            for (r in recipes) require(out.put(r.key, r) == null) { "Recipe ${r.key} is listed twice" }
            return out
        }

        private fun pinsByKey(pins: List<Pin>): SortedMap<String, Pin> {
            val out = TreeMap<String, Pin>()
            for (p in pins) require(out.put(p.key, p) == null) { "Key ${p.key} is pinned twice" }
            return out
        }
    }

    /** The state of one [run]: what each key resolved to so far. */
    private inner class RunState(private val space: KeySpace) : KeyLookup {
        private val targets = HashMap<String, Target>()
        private val results = TreeMap<String, ResolvedEntry>()
        private val misses = TreeMap<String, String>()
        private val events = ArrayList<Pair<String, String>>()
        private val prints = TreeMap<String, Fingerprint>()
        private val partlyChecked = TreeSet<String>()

        override fun className(key: String): String? = classOf(key)?.name

        override fun invokeKeys(key: String): Set<String>? =
            (targets[key] as? MethodTarget)?.let { t -> t.methods.mapTo(TreeSet()) { callKey(t.cls.name, it.name, it.params, it.returns) } }

        override fun fieldOf(key: String): Pair<String, String>? =
            (targets[key] as? FieldTarget)?.let { it.cls.name to it.field.name }

        override fun methodInfos(key: String): List<MethodInfo>? = (targets[key] as? MethodTarget)?.methods

        override fun methodAnnotationValues(className: String): Set<String> = index.methodAnnotationValues(className)

        fun result(): EngineResult {
            val entries = TreeMap<String, ResolvedEntry>()
            val anchors = TreeMap<String, ResolvedEntry>()
            for ((key, entry) in results) {
                if (key in space.catalog) entries[key] = entry else anchors[key] = entry
            }
            val sorted = events.sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second }).map { it.second }
            return EngineResult(entries, Fingerprints(prints), sorted, misses, anchors, partlyChecked)
        }

        fun resolve(key: String) {
            val kind = space.kinds.getValue(key)
            val recipe = space.recipes[key]
            val pin = space.pins[key]
            val outcome = recipe?.let { evaluate(it) }
            val recipeNote = when (outcome) {
                null -> "No recipe"
                is Miss -> outcome.note
                is Found -> null
            }
            when {
                pin != null -> applyPin(key, kind, recipe, pin, outcome)
                space.isPinOnly(key) -> unresolved(key, kind, "manual", PIN_ONLY_NOTE)
                outcome is Found -> {
                    record(key, ResolvedEntry(kind, outcome.value, "resolved", "recipe"), outcome.target)
                    noteSharedName(key, outcome.target)
                }
                else -> fallBack(key, kind, recipe, recipeNote ?: "No recipe")
            }
        }

        /** The mod attaches to methods by name, so other methods with the found one's name are worth a look. */
        private fun noteSharedName(key: String, target: Target) {
            val found = target as? MethodTarget ?: return
            if (key !in space.catalog) return // helper anchors are never hooked
            val name = found.methods.single().name
            if (name == CONSTRUCTOR) return
            val count = found.cls.methods.count { it.name == name }
            if (count > 1) event(key, "$key: ${found.cls.name} has $count methods named $name; a hook by name attaches to all of them")
        }

        // ---- pins ----

        private fun applyPin(key: String, kind: String, recipe: Recipe?, pin: Pin, outcome: RecipeOutcome?) {
            val recipePart = when (outcome) {
                null -> "No recipe"
                is Miss -> outcome.note
                is Found -> "Recipe found ${outcome.value}"
            }
            if (outcome is Found && outcome.value != pin.value) {
                event(key, "Conflict on $key: the recipe says ${outcome.value}, the pin says ${pin.value}")
            }
            when (val check = checkPin(key, kind, recipe, pin.value)) {
                is PinOk -> {
                    val agrees = outcome is Found && outcome.value == pin.value
                    val target = if (outcome is Found && outcome.value == pin.value) outcome.target else check.target
                    if (check.partly != null) {
                        partlyChecked += key
                        event(key, "The name a person set for $key was only partly checked: ${check.partly}")
                    }
                    record(key, ResolvedEntry(kind, pin.value, "resolved", "manual"), target)
                    if (!agrees) {
                        misses[key] = "$recipePart; set by a person" + if (check.partly != null) " (only partly checked)" else ""
                    }
                }
                is PinFailed -> {
                    record(key, ResolvedEntry(kind, "", "unresolved", "manual", "A person set this name, but it failed a check: ${check.why}"), null)
                    misses[key] = "$recipePart; a person set this name, but it failed a check: ${check.why}"
                }
            }
        }

        private fun checkPin(key: String, kind: String, recipe: Recipe?, value: String): PinOutcome {
            if (value.isEmpty()) return PinFailed("the name is empty")
            if (kind == "text") {
                // a hand-set text (for example a file name): it must be a text some class of the app holds exactly
                return if (index.classes.any { value in it.strings }) PinOk(TextTarget(value)) else PinFailed("the app's code holds no text \"$value\"")
            }
            if (kind == "readable" && space.isPinOnly(key)) {
                // used by the mod as part of a class name, so it only has to appear in one
                return if (index.classes.any { it.name.contains(value) }) PinOk(TextTarget(value)) else PinFailed("no class name contains \"$value\"")
            }
            return when (kind) {
                "class", "readable" -> index.byName(value)?.let { PinOk(ClassTarget(it)) }
                    ?: PinFailed("there is no class named $value")
                "method" -> pinMethod(key, recipe, value)
                "field" -> pinField(key, recipe, value)
                "arg" -> pinArg(key, recipe, value)
                else -> PinFailed("its kind \"$kind\" is unknown")
            }
        }

        /*
         * A member pin with no linked class (no recipe, and not named under a class key) can't be checked against its
         * class. It still gets the check that needs no class: some class in the app has a member of that name. It is
         * then applied, so the mod keeps working, and reported as only partly checked (event, count, report line).
         */

        private fun pinMethod(key: String, recipe: Recipe?, name: String): PinOutcome {
            val ownerKey = ownerKeyOf(key, recipe) ?: return if (index.classes.any { c -> c.methods.any { it.name == name } }) {
                PinOk(null, partly = "no class is linked to it, so it was only checked that some class has a method named $name")
            } else {
                PinFailed("no class has a method named $name")
            }
            val cls = classOf(ownerKey) ?: return PinFailed("its class ($ownerKey) was not found")
            val places = methodsNamed(cls, name)
            if (places.isEmpty()) return PinFailed("${cls.name} has no method named $name")
            // inherited from several interfaces: the name is there, but which declaration is meant is unsure
            val one = places.singleOrNull() ?: return PinOk(null)
            return PinOk(MethodTarget(one.first, one.second))
        }

        private fun pinField(key: String, recipe: Recipe?, name: String): PinOutcome {
            val ownerKey = ownerKeyOf(key, recipe) ?: return if (index.classes.any { c -> c.fields.any { it.name == name } }) {
                PinOk(null, partly = "no class is linked to it, so it was only checked that some class has a field named $name")
            } else {
                PinFailed("no class has a field named $name")
            }
            val cls = classOf(ownerKey) ?: return PinFailed("its class ($ownerKey) was not found")
            val (declaring, fields) = fieldsNamed(cls, name) ?: return PinFailed("${cls.name} has no field named $name")
            val types = namedTypes(recipe) ?: return PinFailed("the type its recipe names was not found")
            val fitting = fields.filter { f -> types.all { it == f.type } }
            if (fitting.isEmpty()) return PinFailed("field $name of ${declaring.name} is a ${fields.first().type}, not a ${types.first()}")
            // two fields with one name: the name is fine, but nothing can be linked to it
            return PinOk(fitting.singleOrNull()?.let { FieldTarget(declaring, it) })
        }

        private fun pinArg(key: String, recipe: Recipe?, value: String): PinOutcome {
            val i = if (INPUT_NUMBER.matches(value)) value.toInt() else return PinFailed("\"$value\" is not an input number")
            val site = when (val s = argSite(key, recipe)) {
                is Site -> s
                is Unlinked -> return PinOk(null, partly = "no method is linked to it, so only its number was checked")
                is NoSite -> return PinFailed(s.why)
            }
            val withInput = site.methods.filter { i < it.params.size }
            if (withInput.isEmpty()) {
                return PinFailed("its method takes only ${site.methods.maxOfOrNull { it.params.size } ?: 0} inputs")
            }
            val types = namedTypes(recipe) ?: return PinFailed("the type its recipe names was not found")
            val fitting = withInput.filter { m -> types.all { it == m.params[i] } }
            if (fitting.isEmpty()) {
                val m = withInput.first()
                return PinFailed("input $i of ${site.cls.name}.${m.name} is a ${m.params[i]}, not a ${types.first()}")
            }
            return PinOk(ArgTarget(site.cls, fitting, i))
        }

        /** The types the recipe's top-level `type` conditions name (empty without a recipe); null if one is missing. */
        private fun namedTypes(recipe: Recipe?): List<String>? {
            val out = ArrayList<String>()
            for (c in recipe?.where.orEmpty()) if (c is TypeIs) out += c.type.resolve(this) ?: return null
            return out
        }

        // ---- recipes ----

        private fun evaluate(r: Recipe): RecipeOutcome {
            val refs = r.refs()
            for (k in refs.classes) if (classOf(k) == null) return Miss(needs(k))
            for (k in refs.methods) if (targets[k] !is MethodTarget) return Miss(needs(k))
            for (k in refs.fields) if (targets[k] !is FieldTarget) return Miss(needs(k))
            // from here on every key the recipe links to has its class, method or field
            val matches: List<Found> = when (r.kind) {
                "class", "readable" -> classesMatching(r).map { Found(ClassTarget(it), it.name) }
                "method" -> {
                    val cls = r.owner?.let { classOf(it) } ?: return Miss("Recipe has no class to search in")
                    cls.methods.filter { m -> holdsAll(r, MethodSubject(cls, m)) }
                        .map { Found(MethodTarget(cls, listOf(it)), it.name) }
                }
                "field" -> {
                    val cls = r.owner?.let { classOf(it) } ?: return Miss("Recipe has no class to search in")
                    cls.fields.filter { f -> holdsAll(r, FieldSubject(cls, f)) }
                        .map { Found(FieldTarget(cls, it), it.name) }
                }
                "arg" -> {
                    val site = when (val s = argSite(r.key, r)) {
                        is Site -> s
                        is NoSite -> return Miss("Recipe can't search: ${s.why}")
                        is Unlinked -> return Miss("Recipe names no method")
                    }
                    val out = ArrayList<Found>()
                    for (m in site.methods) {
                        for (i in m.params.indices) {
                            if (holdsAll(r, ArgSubject(site.cls, m, i))) out += Found(ArgTarget(site.cls, listOf(m), i), i.toString())
                        }
                    }
                    out
                }
                else -> return Miss("Recipe has an unknown kind")
            }
            return matches.singleOrNull() ?: Miss("Recipe matched ${matches.size} ${noun(r.kind, matches.size)}")
        }

        private fun needs(key: String): String = "Recipe needs $key, which ${whyUnusable(key)}"

        /** Why a linked key has no class, method or field to use. Only a pin can be resolved without one. */
        private fun whyUnusable(key: String): String = when (results[key]?.status) {
            "resolved" -> "a person set, but which can't be tied to one place in the code"
            "changed" -> "changed in this version"
            else -> "was not found"
        }

        private fun classesMatching(r: Recipe): List<ClassInfo> {
            val exact = r.where.firstNotNullOfOrNull { (it as? NameIs)?.name }
            val pool = if (exact != null) listOfNotNull(index.byName(exact)) else index.classes
            return pool.filter { holdsAll(r, ClassSubject(it)) }
        }

        private fun holdsAll(r: Recipe, s: Subject): Boolean = r.where.all { it.holds(s, this@RunState) }

        // ---- similarity fallback ----

        private fun fallBack(key: String, kind: String, recipe: Recipe?, recipeNote: String) {
            val earlier = previous
            if (kind == "readable" || earlier == null) return unresolved(key, kind, "recipe", recipeNote)
            val before = earlier.byKey[key]
                ?: return unresolved(key, kind, "recipe", "$recipeNote; nothing from the earlier version to compare with")
            when (val f = lookAlike(key, kind, recipe, before)) {
                is LookAlikeFound -> {
                    record(key, ResolvedEntry(kind, f.value, "resolved", "fingerprint"), f.target)
                    event(key, "Found $key by similarity (${f.percent}% alike): ${f.value}; please check it")
                    misses[key] = "$recipeNote; found by similarity (${f.percent}% alike)"
                }
                is LookAlikeChanged -> {
                    val note = "$recipeNote; a look-alike was found, but ${f.what} (apart from that it is ${f.percent}% alike)"
                    record(key, ResolvedEntry(kind, "", "changed", "fingerprint", note), null)
                    misses[key] = note
                }
                is NoLookAlike -> unresolved(key, kind, "fingerprint", "$recipeNote; ${f.why}")
            }
        }

        /**
         * The look-alike of [before]. Only the full score (every item, shape included) can resolve a key, as strict
         * as ever. Rule 5 is decided apart from that: a member whose score without its shape ([itemsWithoutShape])
         * clears the same bar and lead, and whose shape differs, is `changed` (a changed shape lowers the full score,
         * so the full score alone would mostly call it "not found").
         */
        private fun lookAlike(key: String, kind: String, recipe: Recipe?, before: Fingerprint): LookAlike {
            val candidates: List<Candidate> = when (kind) {
                "class" -> maker.scoreClasses(index.classes, before, FLOOR_PERCENT)
                    .map { Candidate(ClassTarget(it.cls), it.cls.name, it.fingerprint, it.score, null) }
                "method" -> {
                    val cls = ownerKeyOf(key, recipe)?.let { classOf(it) } ?: return NoLookAlike(NO_CLASS)
                    val scorer = MemberScorer(kind, before)
                    cls.methods.map { m -> scorer.candidate(MethodTarget(cls, listOf(m)), m.name, maker.ofMethod(cls, m)) }
                }
                "field" -> {
                    val cls = ownerKeyOf(key, recipe)?.let { classOf(it) } ?: return NoLookAlike(NO_CLASS)
                    val scorer = MemberScorer(kind, before)
                    cls.fields.map { f -> scorer.candidate(FieldTarget(cls, f), f.name, maker.ofField(cls, f)) }
                }
                "arg" -> {
                    val site = argSite(key, recipe) as? Site ?: return NoLookAlike(NO_METHOD)
                    val scorer = MemberScorer(kind, before)
                    val out = ArrayList<Candidate>()
                    for (m in site.methods) {
                        for (i in m.params.indices) {
                            out += scorer.candidate(ArgTarget(site.cls, listOf(m), i), i.toString(), maker.ofArg(site.cls, m, i))
                        }
                    }
                    out
                }
                else -> return NoLookAlike("no look-alike search for this kind of name")
            }

            val full = pick(candidates) { it.score }
            val b = full.best
            val problem = when {
                b == null || !b.score.atLeast(FLOOR_PERCENT) -> "no close look-alike was found"
                !b.score.atLeast(ACCEPT_PERCENT) ->
                    "the closest look-alike is only ${b.score.percent()}% alike (needs $ACCEPT_PERCENT%)"
                !b.score.leads(full.second, MARGIN_PERCENT) ->
                    "two look-alikes are too close to tell apart (${b.score.percent()}% and ${full.second.percent()}%)"
                else -> null
            }
            if (problem == null && b != null) {
                // a member look-alike is always taken from the class found for its owner, so it belongs to it
                describeShapeChange(kind, before, b.fingerprint)?.let {
                    return LookAlikeChanged(it, (b.looseScore ?: b.score).percent())
                }
                typeProblem(kind, recipe, b.target)?.let { return NoLookAlike("the look-alike failed a check: $it") }
                linkProblem(recipe, b.target)?.let { return NoLookAlike("the look-alike failed a check: $it") }
                if (onlyTypeMatches(kind, before, b.fingerprint)) return NoLookAlike("only its type matches, which proves nothing")
                return LookAlikeFound(b.target, b.value, b.score.percent())
            }
            return changedApartFromShape(kind, before, candidates) ?: NoLookAlike(problem ?: "no close look-alike was found")
        }

        /** Rule 5 when the changed shape itself kept the full score down: judged on the score without the shape. */
        private fun changedApartFromShape(kind: String, before: Fingerprint, candidates: List<Candidate>): LookAlike? {
            val loose = pick(candidates) { it.looseScore ?: Score.ZERO }
            val b = loose.best ?: return null
            val score = b.looseScore ?: return null
            if (!score.atLeast(ACCEPT_PERCENT) || !score.leads(loose.second, MARGIN_PERCENT)) return null
            if (sharesOnlyNameShape(kind, before, b.fingerprint)) return null
            val what = describeShapeChange(kind, before, b.fingerprint) ?: return null
            return LookAlikeChanged(what, score.percent())
        }

        /**
         * A field's name shape (usually just `*`) is no evidence on its own: something else must be shared too
         * (a toString label, a stored input, a text, a call).
         */
        private fun sharesOnlyNameShape(kind: String, before: Fingerprint, now: Fingerprint): Boolean =
            before.itemsWithoutShape(kind).intersect(now.itemsWithoutShape(kind)).all { it.startsWith(NAME_SHAPE_ITEM) }

        /**
         * A field or method with a scrambled name whose type or signature is all it has in common with [now]. A
         * readable name still counts as evidence, and an input's method is already known, so its type can settle it.
         */
        private fun onlyTypeMatches(kind: String, before: Fingerprint, now: Fingerprint): Boolean =
            (kind == "field" || kind == "method") && before.shape.startsWith("*") && sharesOnlyNameShape(kind, before, now)

        /** Best candidate by [scoreOf] and the next best score; equal scores make the second equal to the best. */
        private fun pick(candidates: List<Candidate>, scoreOf: (Candidate) -> Score): Pick {
            var best: Candidate? = null
            var second = Score.ZERO
            for (c in candidates) {
                val b = best
                if (b == null || scoreOf(c) > scoreOf(b)) {
                    if (b != null) second = scoreOf(b)
                    best = c
                } else if (scoreOf(c) > second) {
                    second = scoreOf(c)
                }
            }
            return Pick(best, second)
        }

        /**
         * The recipe's conditions that name another key, run on the accepted look-alike: linked keys must agree
         * (for example `{"extends": {"key": ...}}` on a class). Top-level `type` conditions are [typeProblem]'s.
         */
        private fun linkProblem(recipe: Recipe?, target: Target): String? {
            if (recipe == null) return null
            val subject = subjectOf(target) ?: return null
            for (c in recipe.where) {
                if (c is TypeIs) continue
                val links = KeyRefs().also { c.addRefs(it) }.all
                if (links.isEmpty()) continue
                for (k in links) if (targets[k] == null) return "it can't be compared with $k, which ${whyUnusable(k)}"
                if (!c.holds(subject, this)) return "it does not agree with ${links.joinToString(" and ")} (\"${c.jsonName}\")"
            }
            return null
        }

        private fun subjectOf(t: Target): Subject? = when (t) {
            is ClassTarget -> ClassSubject(t.cls)
            is MethodTarget -> t.methods.singleOrNull()?.let { MethodSubject(t.cls, it) }
            is FieldTarget -> FieldSubject(t.cls, t.field)
            is ArgTarget -> t.methods.singleOrNull()?.let { ArgSubject(t.cls, it, t.index) }
            is TextTarget -> null
        }

        /** A field's or input's type against the type its recipe names, if any. */
        private fun typeProblem(kind: String, recipe: Recipe?, target: Target): String? {
            if (kind != "field" && kind != "arg") return null
            val types = namedTypes(recipe) ?: return "the type its recipe names was not found"
            val actual = when (target) {
                is FieldTarget -> target.field.type
                is ArgTarget -> target.methods.first().params[target.index]
                else -> return null
            }
            val wanted = types.firstOrNull { it != actual } ?: return null
            return "it is a $actual, not a $wanted"
        }

        // ---- links between keys ----

        private fun classOf(key: String): ClassInfo? = (targets[key] as? ClassTarget)?.cls

        /** The class key a method or field key belongs to: its recipe's owner, else the key it is named under. */
        private fun ownerKeyOf(key: String, recipe: Recipe?): String? = recipe?.owner ?: space.linkedParent(key)

        /** The methods whose inputs an arg key is about. */
        private fun argSite(key: String, recipe: Recipe?): ArgSite {
            if (recipe == null) {
                val methodKey = space.linkedParent(key) ?: return Unlinked
                val t = targets[methodKey] as? MethodTarget ?: return noMethod(methodKey)
                return Site(t.cls, t.methods)
            }
            val methodKey = recipe.method ?: return Unlinked
            if (methodKey == CONSTRUCTOR) {
                val ownerKey = recipe.owner ?: return Unlinked
                val cls = classOf(ownerKey) ?: return NoSite("its class ($ownerKey) was not found")
                val constructors = cls.methods.filter { it.name == CONSTRUCTOR }
                if (constructors.isEmpty()) return NoSite("${cls.name} has no constructor")
                return Site(cls, constructors)
            }
            val t = targets[methodKey] as? MethodTarget ?: return noMethod(methodKey)
            val ownerKey = recipe.owner
            if (ownerKey != null) {
                val cls = classOf(ownerKey) ?: return NoSite("its class ($ownerKey) was not found")
                // a pinned method may be declared in a superclass or interface of the owner (see methodsNamed)
                if (t.cls.name !in ancestorNames(cls)) {
                    return NoSite("its method ($methodKey) is in ${t.cls.name}, which is not ${cls.name} (found for $ownerKey) or one it inherits from")
                }
                // ... but constructors are not inherited
                if (t.cls.name != cls.name && t.methods.any { it.name == CONSTRUCTOR }) {
                    return NoSite("its method ($methodKey) is a constructor of ${t.cls.name}, not of ${cls.name} (found for $ownerKey)")
                }
            }
            return Site(t.cls, t.methods)
        }

        /**
         * A method key that has no usable method: not found at all, or set by a person where nothing could be
         * checked (then its inputs can't be checked either, but that is no reason to refuse them).
         */
        private fun noMethod(methodKey: String): ArgSite =
            if (results[methodKey]?.status == "resolved") Unlinked else NoSite("its method ($methodKey) ${whyUnusable(methodKey)}")

        /**
         * Where a method with this name is declared, for pins (a person may name an inherited method): [cls] or the
         * nearest superclass that has one (nearest wins, as in Java); else every interface of the class or its
         * superclasses that has one, sorted by name. Several interfaces means the declaration is unsure; none means
         * the name isn't there. Constructors and static initialisers are never inherited: only [cls]'s own count.
         */
        private fun methodsNamed(cls: ClassInfo, name: String): List<Pair<ClassInfo, List<MethodInfo>>> {
            if (name == CONSTRUCTOR || name == STATIC_INIT) {
                val own = cls.methods.filter { it.name == name }
                return if (own.isEmpty()) emptyList() else listOf(cls to own)
            }
            val chain = superChain(cls)
            for (c in chain) {
                val found = c.methods.filter { it.name == name }
                if (found.isNotEmpty()) return listOf(c to found)
            }
            return interfacesOf(chain)
                .mapNotNull { i -> i.methods.filter { it.name == name }.takeIf { it.isNotEmpty() }?.let { i to it } }
                .sortedBy { it.first.name }
        }

        /** [cls], its superclasses and every interface they have, as far as they are in this app. */
        private fun ancestorNames(cls: ClassInfo): Set<String> {
            val chain = superChain(cls)
            return (chain + interfacesOf(chain)).mapTo(HashSet()) { it.name }
        }

        /** Every interface of the given classes, and their interfaces in turn, that is in this app. */
        private fun interfacesOf(classes: List<ClassInfo>): List<ClassInfo> {
            val out = ArrayList<ClassInfo>()
            val seen = HashSet<String>()
            val todo = ArrayDeque<String>()
            for (c in classes) todo.addAll(c.interfaces)
            while (true) {
                val next = todo.poll() ?: break
                if (!seen.add(next)) continue
                val i = index.byName(next) ?: continue
                out += i
                todo.addAll(i.interfaces)
            }
            return out
        }

        /** Fields with this name in [cls], else in the nearest superclass that has any. */
        private fun fieldsNamed(cls: ClassInfo, name: String): Pair<ClassInfo, List<FieldInfo>>? {
            for (c in superChain(cls)) {
                val found = c.fields.filter { it.name == name }
                if (found.isNotEmpty()) return c to found
            }
            return null
        }

        /** [cls] and its superclasses that are in this app, nearest first. */
        private fun superChain(cls: ClassInfo): List<ClassInfo> {
            val out = ArrayList<ClassInfo>()
            val seen = HashSet<String>()
            var c: ClassInfo? = cls
            while (c != null && seen.add(c.name)) {
                out += c
                c = c.superName?.let { index.byName(it) }
            }
            return out
        }

        // ---- results ----

        private fun unresolved(key: String, kind: String, via: String, note: String) {
            record(key, ResolvedEntry(kind, "", "unresolved", via, note), null)
            misses[key] = note
        }

        /** Stores a key's entry; a resolved key's target is kept for later keys and gives its fingerprint. */
        private fun record(key: String, entry: ResolvedEntry, target: Target?) {
            results[key] = entry
            val fresh = if (entry.status == "resolved" && target != null) {
                targets[key] = target
                fingerprintOf(target)
            } else {
                null
            }
            // without a fresh one, the earlier fingerprint is carried on, so a later version can still look for it
            val kept = fresh ?: previous?.byKey?.get(key)
            if (kept != null) prints[key] = kept
        }

        private fun fingerprintOf(t: Target): Fingerprint? = when (t) {
            is ClassTarget -> maker.ofClass(t.cls)
            is MethodTarget -> t.methods.singleOrNull()?.let { maker.ofMethod(t.cls, it) }
            is FieldTarget -> maker.ofField(t.cls, t.field)
            is ArgTarget -> t.methods.singleOrNull()?.let { maker.ofArg(t.cls, it, t.index) }
            is TextTarget -> null
        }

        private fun event(key: String, text: String) {
            events += key to text
        }
    }
}

private const val STATIC_INIT = "<clinit>"

/** How [Fingerprint.items] tags the shape (for a field: its name shape). */
private const val NAME_SHAPE_ITEM = "shape:"

private const val NO_CLASS = "no class to look in for a look-alike"
private const val NO_METHOD = "no method to look in for a look-alike"
private val INPUT_NUMBER = Regex("0|[1-9][0-9]{0,3}")

private fun noun(kind: String, n: Int): String {
    val (one, many) = when (kind) {
        "method" -> "method" to "methods"
        "field" -> "field" to "fields"
        "arg" -> "input" to "inputs"
        else -> "class" to "classes"
    }
    return if (n == 1) one else many
}

/** What a key resolved to. */
private sealed interface Target
private class ClassTarget(val cls: ClassInfo) : Target
private class MethodTarget(val cls: ClassInfo, val methods: List<MethodInfo>) : Target
private class FieldTarget(val cls: ClassInfo, val field: FieldInfo) : Target
private class ArgTarget(val cls: ClassInfo, val methods: List<MethodInfo>, val index: Int) : Target

/** A pin-only readable key (text the mod looks for inside class names), or a hand-set `text` key's value. */
private class TextTarget(val text: String) : Target

private sealed interface RecipeOutcome
private class Found(val target: Target, val value: String) : RecipeOutcome
private class Miss(val note: String) : RecipeOutcome

private sealed interface PinOutcome

/**
 * The pin passed its checks. [target] is null when nothing can be linked to it. [partly] says, in plain words, what
 * could not be checked because no class or method is linked to the key; null when every check ran.
 */
private class PinOk(val target: Target?, val partly: String? = null) : PinOutcome
private class PinFailed(val why: String) : PinOutcome

private sealed interface ArgSite
private class Site(val cls: ClassInfo, val methods: List<MethodInfo>) : ArgSite
private object Unlinked : ArgSite
private class NoSite(val why: String) : ArgSite

/** A look-alike candidate: [score] over all items; [looseScore] without the shape (members only, else null). */
private class Candidate(
    val target: Target,
    val value: String,
    val fingerprint: Fingerprint,
    val score: Score,
    val looseScore: Score?,
)

/** Scores member candidates against one earlier fingerprint, with and without the shape. */
private class MemberScorer(private val kind: String, before: Fingerprint) {
    private val all = before.items()
    private val loose = before.itemsWithoutShape(kind)

    fun candidate(target: Target, value: String, fp: Fingerprint) =
        Candidate(target, value, fp, Score.of(all, fp.items()), Score.of(loose, fp.itemsWithoutShape(kind)))
}

private class Pick(val best: Candidate?, val second: Score)

private sealed interface LookAlike
private class LookAlikeFound(val target: Target, val value: String, val percent: Int) : LookAlike
private class LookAlikeChanged(val what: String, val percent: Int) : LookAlike
private class NoLookAlike(val why: String) : LookAlike

/**
 * Every key of one run (catalog keys and helper anchors), what kind each is, what each links to, and the order to
 * handle them in. Building it checks recipes and pins against the catalog.
 */
private class KeySpace(
    catalogKeys: List<CatalogKey>,
    val recipes: SortedMap<String, Recipe>,
    val pins: SortedMap<String, Pin>,
) {
    val catalog = TreeMap<String, CatalogKey>()
    val kinds = TreeMap<String, String>()
    private val deps = TreeMap<String, SortedSet<String>>()
    val order: List<String>

    init {
        for (k in catalogKeys) {
            require(catalog.put(k.key, k) == null) { "The catalog lists ${k.key} twice" }
            kinds[k.key] = k.kind
        }
        for ((key, r) in recipes) {
            val c = catalog[key]
            if (c == null) {
                require(key.startsWith(Recipes.ANCHOR_PREFIX)) {
                    "Recipe $key is for a name that is not in the catalog (a helper recipe's key must start with \"${Recipes.ANCHOR_PREFIX}\")"
                }
                kinds[key] = r.kind
            } else {
                require(!isPinOnly(key)) { "Recipe $key: only a person can set this name (pin-only), so it can't have a recipe" }
                require(r.kind == c.kind || (c.kind == "readable" && r.kind == "class")) {
                    "Recipe $key is a ${r.kind} recipe, but the catalog lists $key as a ${c.kind}"
                }
            }
        }
        for ((key, r) in recipes) {
            val refs = r.refs()
            for (k in refs.classes) require(isClassLike(k)) { "Recipe $key links to $k, which is not a known class key" }
            for (k in refs.methods) require(kinds[k] == "method") { "Recipe $key links to $k, which is not a known method key" }
            for (k in refs.fields) require(kinds[k] == "field") { "Recipe $key links to $k, which is not a known field key" }
        }
        for (key in pins.keys) require(key in kinds) { "A pin is set for $key, which is not in the catalog" }
        for (key in kinds.keys) {
            deps[key] = recipes[key]?.refs()?.all ?: TreeSet<String>().also { set -> linkedParent(key)?.let { set += it } }
        }
        order = dependencyOrder()
    }

    fun isPinOnly(key: String): Boolean = catalog[key]?.hint?.startsWith(RecipeEngine.PIN_ONLY_PREFIX) == true

    private fun isClassLike(key: String): Boolean {
        val kind = kinds[key]
        return (kind == "class" || kind == "readable") && !isPinOnly(key)
    }

    /**
     * For a key without a recipe, the key it is named under when that key is its natural owner:
     * `a.b.c` (method or field) → class key `a.b`; `a.b.c.d` (arg) → method key `a.b.c`.
     */
    fun linkedParent(key: String): String? {
        if (recipes.containsKey(key)) return null
        val parent = key.substringBeforeLast('.', "")
        if (parent.isEmpty()) return null
        return when (kinds[key]) {
            "method", "field" -> parent.takeIf { isClassLike(it) }
            "arg" -> parent.takeIf { kinds[it] == "method" }
            else -> null
        }
    }

    /** [onlyKeys] plus every key they link to, directly or not; all keys when null. */
    fun closure(onlyKeys: Set<String>?): Set<String> {
        if (onlyKeys == null) return kinds.keys
        val out = TreeSet<String>()
        val todo = ArrayDeque<String>()
        for (k in onlyKeys.sorted()) {
            require(k in kinds) { "There is no key named $k" }
            todo.add(k)
        }
        while (true) {
            val k = todo.poll() ?: break
            if (out.add(k)) todo.addAll(deps.getValue(k))
        }
        return out
    }

    /** Keys sorted so each comes after the keys it links to; a loop throws [IllegalArgumentException]. */
    private fun dependencyOrder(): List<String> {
        val out = ArrayList<String>(kinds.size)
        val done = HashSet<String>()
        val path = LinkedHashSet<String>()
        fun visit(k: String) {
            if (k in done) return
            if (!path.add(k)) {
                val loop = path.dropWhile { it != k } + k
                throw IllegalArgumentException("These recipes depend on each other in a loop: ${loop.joinToString(" -> ")}")
            }
            for (d in deps.getValue(k)) visit(d)
            path.remove(k)
            done += k
            out += k
        }
        for (k in kinds.keys) visit(k)
        return out
    }
}
