package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Pure planning engine for schema selection, fusion, join closure, and budget caps.
 */
public final class SchemaSelectionPlanner {

    private static final Pattern QUALIFIED_COLUMN_PATTERN = Pattern
            .compile("\\b([A-Za-z_][\\w]*)\\.([A-Za-z_][\\w]*)\\b");

    private SchemaSelectionPlanner() {
    }

    public record PlanInput(SemanticModel model, String question, String interpretedQuestion, List<String> historySql,
            List<ScoredFragment> denseHits, Map<String, SchemaFragment> catalog, SelectionMode targetMode,
            PlannerOptions options) {
        public PlanInput {
            Objects.requireNonNull(model, "model must not be null");
            Objects.requireNonNull(question, "question must not be null");
            interpretedQuestion = interpretedQuestion != null ? interpretedQuestion : "";
            historySql = historySql != null ? List.copyOf(historySql) : List.of();
            denseHits = denseHits != null ? List.copyOf(denseHits) : List.of();
            catalog = catalog != null ? Map.copyOf(catalog) : Map.of();
            Objects.requireNonNull(targetMode, "targetMode must not be null");
            options = options != null ? options : PlannerOptions.DEFAULT;
        }
    }

    public static SchemaPromptSelection plan(PlanInput input) {
        SemanticModel model = input.model();
        PlannerOptions options = input.options();
        SelectionMode mode = input.targetMode();

        if (mode == SelectionMode.FULL) {
            return SchemaPromptSelection.full(model);
        }

        Map<String, SchemaFragment> catalog = input.catalog();
        if (catalog.isEmpty()) {
            List<SchemaFragment> frags = SchemaFragmentFactory.createFragments(model);
            catalog = frags.stream().collect(Collectors.toMap(SchemaFragment::id, f -> f));
        }

        // 1. Fuse scores
        String qCombined = (input.question() + " "
                + (input.interpretedQuestion() != null ? input.interpretedQuestion() : "")).toLowerCase(Locale.ROOT);

        // Keyword hits
        Map<String, Double> keywordScores = new HashMap<>();
        Set<String> keywordTables = new LinkedHashSet<>(
                matchKeywordTables(model, input.question(), input.interpretedQuestion()));
        for (String tbl : keywordTables) {
            String tableFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.TABLE, tbl,
                    "-", "-");
            keywordScores.put(tableFragId, 1.0);
        }

        Set<String> keywordTerms = new LinkedHashSet<>(
                matchKeywordTerms(model, input.question(), input.interpretedQuestion()));
        for (String termName : keywordTerms) {
            String termFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.BUSINESS_TERM,
                    "-", "-", SchemaFragmentFactory.sha256Hex16(termName.trim()));
            keywordScores.put(termFragId, 1.0);
        }

        String normalizedQuestion = normalizeQuestion(input.question());
        String normalizedInterpreted = normalizeQuestion(input.interpretedQuestion());
        for (SemanticVerifiedQuery vq : model.verifiedQueries()) {
            String normalizedVq = normalizeQuestion(vq.question());
            if (normalizedVq.isEmpty()) {
                continue;
            }
            if (normalizedVq.equals(normalizedQuestion) || normalizedVq.equals(normalizedInterpreted)) {
                String vqFragId = SchemaFragmentFactory.buildId(model.catalog().trim(),
                        SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                        SchemaFragmentFactory.sha256Hex16(vq.question().trim()));
                keywordScores.put(vqFragId, 1.0);
            }
        }

        // History SQL tables (treated with same priority as keyword hits, score 1.0)
        Set<String> historyTables = new LinkedHashSet<>();
        for (String histSql : input.historySql()) {
            if (histSql == null || histSql.isBlank()) {
                continue;
            }
            for (String tblName : model.tableNames()) {
                if (matchesWord(histSql, tblName)) {
                    historyTables.add(tblName);
                    keywordTables.add(tblName);
                    String tableFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.TABLE,
                            tblName, "-", "-");
                    keywordScores.put(tableFragId, 1.0);
                }
            }
        }

        // Fused scores per fragment
        Map<String, Double> fusedFragmentScores = new HashMap<>();
        Set<String> denseColumnsSet = new HashSet<>();

        // Process dense hits (skip unknown or denied)
        for (ScoredFragment dh : input.denseHits()) {
            SchemaFragment frag = catalog.get(dh.id());
            if (frag == null) {
                continue;
            }
            if (frag.kind() == SchemaFragmentKind.COLUMN) {
                if (model.isColumnDenied(frag.tableName(), frag.columnName())) {
                    continue;
                }
                denseColumnsSet.add(frag.tableName() + "." + frag.columnName());
            }
            double score = Math.max(0.0, dh.score());
            fusedFragmentScores.put(frag.id(), score);
        }

        // Merge keyword hits: max(dense, keyword)
        for (Map.Entry<String, Double> kw : keywordScores.entrySet()) {
            fusedFragmentScores.merge(kw.getKey(), kw.getValue(), Math::max);
        }

        // 2. Candidate table scores
        Map<String, Double> tableCandidateScores = new HashMap<>();
        for (SemanticTable table : model.tables()) {
            double maxScore = 0.0;
            // TABLE fragment
            String tableFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.TABLE,
                    table.name(), "-", "-");
            if (fusedFragmentScores.containsKey(tableFragId)) {
                maxScore = Math.max(maxScore, fusedFragmentScores.get(tableFragId));
            }
            // COLUMN fragments
            for (SemanticColumn col : table.columns()) {
                if (table.isColumnDenied(col.name())) {
                    continue;
                }
                String colFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.COLUMN,
                        table.name(), col.name(), "-");
                if (fusedFragmentScores.containsKey(colFragId)) {
                    maxScore = Math.max(maxScore, fusedFragmentScores.get(colFragId));
                }
            }
            // BUSINESS_TERM score if definition mentions table
            for (SemanticBusinessTerm term : model.businessTerms()) {
                if (termMentionsTable(term.definition(), table.name())) {
                    String termFragId = SchemaFragmentFactory.buildId(model.catalog().trim(),
                            SchemaFragmentKind.BUSINESS_TERM, "-", "-",
                            SchemaFragmentFactory.sha256Hex16(term.term().trim()));
                    if (fusedFragmentScores.containsKey(termFragId)) {
                        maxScore = Math.max(maxScore, fusedFragmentScores.get(termFragId));
                    }
                }
            }
            tableCandidateScores.put(table.name(), maxScore);
        }

        // 3. Verified-query pull (FR16)
        List<SemanticVerifiedQuery> scoredVqs = new ArrayList<>();
        Map<SemanticVerifiedQuery, Double> vqScores = new HashMap<>();
        for (SemanticVerifiedQuery vq : model.verifiedQueries()) {
            String vqFragId = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.VERIFIED_QUERY,
                    "-", "-", SchemaFragmentFactory.sha256Hex16(vq.question().trim()));
            double s = fusedFragmentScores.getOrDefault(vqFragId, 0.0);
            if (s > 0.0) {
                scoredVqs.add(vq);
                vqScores.put(vq, s);
            }
        }
        scoredVqs.sort((a, b) -> Double.compare(vqScores.get(b), vqScores.get(a)));

        List<SemanticVerifiedQuery> pullingVqs = scoredVqs.stream().limit(options.maxVerifiedQueryPulls()).toList();

        List<String> verifiedPulledTables = new ArrayList<>();
        Set<String> deferredPulledTables = new LinkedHashSet<>();
        Set<String> keywordOrVerifiedPullTables = new LinkedHashSet<>();
        keywordOrVerifiedPullTables.addAll(keywordTables);
        // Tables named by a matched business term need full column lists in COMPACT
        // mode. Otherwise the LLM only sees PKs and copies invented names from the
        // dialect cheat sheet (e.g. created_at instead of invoices.issued_at).
        for (SemanticTable table : model.tables()) {
            if (isNamedByAnyTerm(table.name(), keywordTerms, model)) {
                keywordOrVerifiedPullTables.add(table.name());
            }
        }

        for (SemanticVerifiedQuery pvq : pullingVqs) {
            double pvqScore = vqScores.getOrDefault(pvq, 0.0);
            List<String> mentionedInVq = new ArrayList<>();
            for (SemanticTable t : model.tables()) {
                if (matchesWord(pvq.sql(), t.name())) {
                    mentionedInVq.add(t.name());
                }
            }
            // Sort by existing candidate score descending, then YAML order
            mentionedInVq.sort((t1, t2) -> {
                int cmp = Double.compare(tableCandidateScores.getOrDefault(t2, 0.0),
                        tableCandidateScores.getOrDefault(t1, 0.0));
                return cmp;
            });
            int count = 0;
            for (String tName : mentionedInVq) {
                if (count < options.maxTablesPerVerifiedQuery()) {
                    if (!verifiedPulledTables.contains(tName)) {
                        verifiedPulledTables.add(tName);
                        keywordOrVerifiedPullTables.add(tName);
                        tableCandidateScores.merge(tName, pvqScore, Math::max);
                    }
                    count++;
                } else {
                    deferredPulledTables.add(tName);
                }
            }
        }

        // 4. Apply max-tables
        // Priority: Keyword (score 1.0) & history -> Verified pulls -> Dense-only (by score descending)
        LinkedHashSet<String> selectedTables = new LinkedHashSet<>();

        // Keep keyword hits in YAML order
        for (SemanticTable t : model.tables()) {
            if (keywordTables.contains(t.name())) {
                if (selectedTables.size() < options.maxTables()) {
                    selectedTables.add(t.name());
                }
            }
        }

        // Verified pulls in pull order (if cap has room)
        for (String pt : verifiedPulledTables) {
            if (selectedTables.size() < options.maxTables()) {
                selectedTables.add(pt);
            } else {
                deferredPulledTables.add(pt);
            }
        }

        // Dense-only tables (score > 0, not already selected) sorted by score descending, then YAML order
        List<String> denseOnlyTables = model.tables().stream().map(SemanticTable::name)
                .filter(name -> !selectedTables.contains(name) && tableCandidateScores.getOrDefault(name, 0.0) > 0.0)
                .sorted((t1, t2) -> Double.compare(tableCandidateScores.getOrDefault(t2, 0.0),
                        tableCandidateScores.getOrDefault(t1, 0.0)))
                .toList();

        for (String dt : denseOnlyTables) {
            if (selectedTables.size() < options.maxTables()) {
                selectedTables.add(dt);
            }
        }

        // 5. Join closure
        // Undirected graph of declared joins
        Map<String, Set<String>> adjacency = new HashMap<>();
        for (SemanticTable table : model.tables()) {
            adjacency.putIfAbsent(table.name(), new HashSet<>());
            for (SemanticJoin join : table.joins()) {
                adjacency.computeIfAbsent(table.name(), k -> new HashSet<>()).add(join.to());
                adjacency.computeIfAbsent(join.to(), k -> new HashSet<>()).add(table.name());
            }
        }

        Set<String> candidateBridges = new LinkedHashSet<>();
        if (options.joinHops() > 0 && !selectedTables.isEmpty()) {
            Deque<String> queue = new ArrayDeque<>(selectedTables);
            Map<String, Integer> dist = new HashMap<>();
            for (String st : selectedTables) {
                dist.put(st, 0);
            }
            while (!queue.isEmpty()) {
                String curr = queue.poll();
                int d = dist.get(curr);
                if (d < options.joinHops()) {
                    for (String neighbor : adjacency.getOrDefault(curr, Set.of())) {
                        if (!dist.containsKey(neighbor)) {
                            dist.put(neighbor, d + 1);
                            queue.add(neighbor);
                            if (model.findTable(neighbor).isPresent()) {
                                candidateBridges.add(neighbor);
                            }
                        }
                    }
                }
            }
        }

        // Rank bridges if > maxBridgeTables
        List<String> sortedBridges = new ArrayList<>(candidateBridges);
        sortedBridges.sort((b1, b2) -> {
            // Rank 1: Bridges that connect two already-selected tables
            int c1 = countConnectedSelected(b1, selectedTables, adjacency);
            int c2 = countConnectedSelected(b2, selectedTables, adjacency);
            boolean conn2_1 = c1 >= 2;
            boolean conn2_2 = c2 >= 2;
            if (conn2_1 != conn2_2) {
                return conn2_1 ? -1 : 1;
            }

            // Rank 2: Contains a dense column hit or deferred verified-query pull
            boolean d1 = hasDenseColHit(b1, denseColumnsSet) || deferredPulledTables.contains(b1);
            boolean d2 = hasDenseColHit(b2, denseColumnsSet) || deferredPulledTables.contains(b2);
            if (d1 != d2) {
                return d1 ? -1 : 1;
            }

            // Rank 3: Named by a selected business-term definition
            boolean t1 = isNamedByAnyTerm(b1, keywordTerms, model);
            boolean t2 = isNamedByAnyTerm(b2, keywordTerms, model);
            if (t1 != t2) {
                return t1 ? -1 : 1;
            }

            // Rank 4: Max column score descending, then YAML order
            double ms1 = maxColumnScore(b1, fusedFragmentScores, model);
            double ms2 = maxColumnScore(b2, fusedFragmentScores, model);
            int sCmp = Double.compare(ms2, ms1);
            if (sCmp != 0) {
                return sCmp;
            }
            return 0; // keeps order in model
        });

        Set<String> selectedBridges = sortedBridges.stream().limit(options.maxBridgeTables())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Set<String> allExpandedTables = new LinkedHashSet<>(selectedTables);
        allExpandedTables.addAll(selectedBridges);

        // 6. Fill columns on every rendered table, including bridges (D13)
        Map<String, List<String>> selectedColumnsByTable = new LinkedHashMap<>();

        // Determine rendered joins: joins where BOTH ends are in allExpandedTables
        Set<String> joinKeyColumns = findJoinKeyColumns(model, allExpandedTables);

        for (SemanticTable table : model.tables()) {
            if (!allExpandedTables.contains(table.name())) {
                continue;
            }

            if (mode == SelectionMode.COMPACT && !keywordOrVerifiedPullTables.contains(table.name())) {
                // In COMPACT mode, tables not in keyword/verified pull only render PKs
                List<String> pkOnly = table.columns().stream().filter(c -> !table.isColumnDenied(c.name()) && c.pk())
                        .map(SemanticColumn::name).toList();
                selectedColumnsByTable.put(table.name(), pkOnly);
                continue;
            }

            // D13 Column selection order:
            // 1. Dense COLUMN hits for that table, highest score first.
            List<SemanticColumn> denseCols = table.columns().stream().filter(c -> !table.isColumnDenied(c.name()))
                    .filter(c -> denseColumnsSet.contains(table.name() + "." + c.name())).sorted((c1, c2) -> {
                        String id1 = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.COLUMN,
                                table.name(), c1.name(), "-");
                        String id2 = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.COLUMN,
                                table.name(), c2.name(), "-");
                        return Double.compare(fusedFragmentScores.getOrDefault(id2, 0.0),
                                fusedFragmentScores.getOrDefault(id1, 0.0));
                    }).toList();

            // 2. Every primary key
            List<SemanticColumn> pkCols = table.columns().stream()
                    .filter(c -> !table.isColumnDenied(c.name()) && c.pk()).toList();

            // 3. Every column referenced by a rendered join
            List<SemanticColumn> joinCols = table.columns().stream().filter(c -> !table.isColumnDenied(c.name()))
                    .filter(c -> joinKeyColumns.contains(table.name() + "." + c.name())).toList();

            // 4. Remaining non-denied columns in YAML order:
            // Group A: described columns
            List<SemanticColumn> describedCols = table.columns().stream().filter(
                    c -> !table.isColumnDenied(c.name()) && c.description() != null && !c.description().isBlank())
                    .toList();
            // Group B: columns with enums or samples (but no description)
            List<SemanticColumn> enumOrSampleCols = table.columns().stream().filter(
                    c -> !table.isColumnDenied(c.name()) && (c.description() == null || c.description().isBlank()))
                    .filter(c -> (!c.enums().isEmpty() || !c.samples().isEmpty())).toList();
            // Group C: remaining
            List<SemanticColumn> restCols = table.columns().stream().filter(c -> !table.isColumnDenied(c.name()))
                    .filter(c -> (c.description() == null || c.description().isBlank()) && c.enums().isEmpty()
                            && c.samples().isEmpty())
                    .toList();

            LinkedHashSet<String> colNames = new LinkedHashSet<>();
            for (SemanticColumn c : denseCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }
            for (SemanticColumn c : pkCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }
            for (SemanticColumn c : joinCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }
            for (SemanticColumn c : describedCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }
            for (SemanticColumn c : enumOrSampleCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }
            for (SemanticColumn c : restCols) {
                if (colNames.size() < options.maxColumnsPerTable()) {
                    colNames.add(c.name());
                }
            }

            selectedColumnsByTable.put(table.name(), List.copyOf(colNames));
        }

        // 7. Select Business Terms
        // Keyword hits -> dense hits -> mention selected table
        LinkedHashSet<String> selectedTerms = new LinkedHashSet<>();
        // 1. Keyword hits
        for (SemanticBusinessTerm term : model.businessTerms()) {
            if (keywordTerms.contains(term.term()) && selectedTerms.size() < options.maxBusinessTerms()) {
                selectedTerms.add(term.term());
            }
        }
        // 2. Dense hits
        List<SemanticBusinessTerm> denseTerms = model.businessTerms().stream()
                .filter(t -> !selectedTerms.contains(t.term())).sorted((t1, t2) -> {
                    String id1 = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.BUSINESS_TERM,
                            "-", "-", SchemaFragmentFactory.sha256Hex16(t1.term().trim()));
                    String id2 = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.BUSINESS_TERM,
                            "-", "-", SchemaFragmentFactory.sha256Hex16(t2.term().trim()));
                    return Double.compare(fusedFragmentScores.getOrDefault(id2, 0.0),
                            fusedFragmentScores.getOrDefault(id1, 0.0));
                }).toList();
        for (SemanticBusinessTerm dt : denseTerms) {
            String id = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.BUSINESS_TERM, "-",
                    "-", SchemaFragmentFactory.sha256Hex16(dt.term().trim()));
            if (fusedFragmentScores.getOrDefault(id, 0.0) > 0.0 && selectedTerms.size() < options.maxBusinessTerms()) {
                selectedTerms.add(dt.term());
            }
        }
        // 3. Definition mentions a selected table
        for (SemanticBusinessTerm term : model.businessTerms()) {
            if (!selectedTerms.contains(term.term()) && selectedTerms.size() < options.maxBusinessTerms()) {
                for (String selT : allExpandedTables) {
                    if (termMentionsTable(term.definition(), selT)) {
                        selectedTerms.add(term.term());
                        break;
                    }
                }
            }
        }

        // 8. Select Verified Queries
        // Pulled examples + further dense/keyword hits whose SQL references ONLY tables in allExpandedTables
        LinkedHashSet<String> selectedVqs = new LinkedHashSet<>();
        for (SemanticVerifiedQuery pvq : pullingVqs) {
            if (selectedVqs.size() < options.maxVerifiedQueries()) {
                selectedVqs.add(pvq.question());
            }
        }
        for (SemanticVerifiedQuery vq : scoredVqs) {
            if (selectedVqs.size() >= options.maxVerifiedQueries()) {
                break;
            }
            if (selectedVqs.contains(vq.question())) {
                continue;
            }
            // Check if SQL references ONLY tables in allExpandedTables
            boolean allInClosedSet = true;
            for (String tName : model.tableNames()) {
                if (matchesWord(vq.sql(), tName) && !allExpandedTables.contains(tName)) {
                    allInClosedSet = false;
                    break;
                }
            }
            if (allInClosedSet) {
                selectedVqs.add(vq.question());
            }
        }

        // 9. Catalog Index (D10, FR17)
        List<String> catalogIndexTableNames = new ArrayList<>();
        int catalogRemaining = 0;
        if (options.includeCatalogIndex()) {
            List<String> unexpanded = model.tables().stream().map(SemanticTable::name)
                    .filter(name -> !allExpandedTables.contains(name)).toList();

            for (int i = 0; i < unexpanded.size(); i++) {
                if (i < options.catalogIndexMaxTables()) {
                    catalogIndexTableNames.add(unexpanded.get(i));
                } else {
                    catalogRemaining++;
                }
            }
        }

        return new SchemaPromptSelection(mode, selectedColumnsByTable, selectedBridges, List.copyOf(selectedTerms),
                List.copyOf(selectedVqs), catalogIndexTableNames, catalogRemaining, denseColumnsSet,
                keywordOrVerifiedPullTables, tableCandidateScores, false);
    }

    public static SchemaPromptSelection expand(SchemaPromptSelection current, Set<String> identifiers,
            SemanticModel model, PlannerOptions options) {
        Objects.requireNonNull(current, "current must not be null");
        Objects.requireNonNull(identifiers, "identifiers must not be null");
        Objects.requireNonNull(model, "model must not be null");
        options = options != null ? options : PlannerOptions.DEFAULT;

        if (identifiers.isEmpty() || current.mode() == SelectionMode.FULL) {
            return current;
        }

        Set<String> tablesToExpand = new LinkedHashSet<>();
        Map<String, Set<String>> columnsToEnsure = new HashMap<>();

        for (String rawId : identifiers) {
            if (rawId == null || rawId.isBlank()) {
                continue;
            }
            String id = rawId.trim();

            // Check if matches a table directly
            Optional<SemanticTable> tblOpt = model.findTable(id);
            if (tblOpt.isPresent()) {
                tablesToExpand.add(tblOpt.get().name());
                continue;
            }

            // Check if qualified table.column
            if (id.contains(".")) {
                String[] parts = id.split("\\.", 2);
                Optional<SemanticTable> qTblOpt = model.findTable(parts[0]);
                if (qTblOpt.isPresent()) {
                    SemanticTable qTbl = qTblOpt.get();
                    if (qTbl.findColumn(parts[1]).isPresent() && !qTbl.isColumnDenied(parts[1])) {
                        tablesToExpand.add(qTbl.name());
                        columnsToEnsure.computeIfAbsent(qTbl.name(), k -> new HashSet<>())
                                .add(qTbl.findColumn(parts[1]).get().name());
                    }
                }
                continue;
            }

            // Check if column exists in any model table
            for (SemanticTable t : model.tables()) {
                Optional<SemanticColumn> colOpt = t.findColumn(id);
                if (colOpt.isPresent() && !t.isColumnDenied(id)) {
                    tablesToExpand.add(t.name());
                    columnsToEnsure.computeIfAbsent(t.name(), k -> new HashSet<>()).add(colOpt.get().name());
                }
            }
        }

        if (tablesToExpand.isEmpty()) {
            return current;
        }

        Map<String, List<String>> newColsByTable = new LinkedHashMap<>(current.selectedColumnsByTable());
        List<String> newCatalogIndex = new ArrayList<>(current.catalogIndexTableNames());

        for (String tName : tablesToExpand) {
            SemanticTable table = model.findTable(tName).orElse(null);
            if (table == null) {
                continue;
            }

            newCatalogIndex.remove(table.name());

            List<String> existingCols = newColsByTable.get(table.name());
            if (existingCols != null) {
                // Already present; add specific requested columns if any
                Set<String> req = columnsToEnsure.getOrDefault(table.name(), Set.of());
                if (!req.isEmpty()) {
                    LinkedHashSet<String> merged = new LinkedHashSet<>(existingCols);
                    for (String c : req) {
                        if (!table.isColumnDenied(c)) {
                            merged.add(c);
                        }
                    }
                    newColsByTable.put(table.name(), List.copyOf(merged));
                }
            } else {
                // Table was newly expanded: fill columns per D13 rules
                LinkedHashSet<String> colNames = new LinkedHashSet<>();
                // If specific requested columns
                Set<String> req = columnsToEnsure.getOrDefault(table.name(), Set.of());
                for (String c : req) {
                    if (!table.isColumnDenied(c)) {
                        colNames.add(c);
                    }
                }
                // Primary keys
                for (SemanticColumn c : table.columns()) {
                    if (!table.isColumnDenied(c.name()) && c.pk() && colNames.size() < options.maxColumnsPerTable()) {
                        colNames.add(c.name());
                    }
                }
                // Remaining in YAML order
                for (SemanticColumn c : table.columns()) {
                    if (!table.isColumnDenied(c.name()) && colNames.size() < options.maxColumnsPerTable()) {
                        colNames.add(c.name());
                    }
                }
                newColsByTable.put(table.name(), List.copyOf(colNames));
            }
        }

        return new SchemaPromptSelection(current.mode(), newColsByTable, current.structuralBridgeTables(),
                current.selectedTerms(), current.selectedVerifiedQuestions(), newCatalogIndex,
                current.catalogIndexRemainingCount(), current.denseColumns(), current.keywordOrVerifiedPullTables(),
                current.tableScores(), current.isTrimmed());
    }

    public static String buildPlanHint(SemanticModel model, Set<String> expandedTableNames,
            List<String> selectedTerms) {
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(expandedTableNames, "expandedTableNames must not be null");
        Objects.requireNonNull(selectedTerms, "selectedTerms must not be null");

        StringBuilder hints = new StringBuilder();
        for (SemanticTable table : model.tables()) {
            if (expandedTableNames.contains(table.name())) {
                hints.append("- Relevant table: `").append(table.name()).append("`");
                if (!table.description().isBlank()) {
                    hints.append(" (").append(table.description()).append(")");
                }
                hints.append("\n");
            }
        }

        for (SemanticBusinessTerm term : model.businessTerms()) {
            if (selectedTerms.contains(term.term())) {
                hints.append("- Applicable business term: **").append(term.term()).append("**: ")
                        .append(term.definition()).append("\n");
            }
        }

        return hints.toString();
    }

    public static String buildSummary(SchemaPromptSelection selection) {
        Objects.requireNonNull(selection, "selection must not be null");
        String tablesStr = String.join(", ", selection.selectedTableNames());
        String termsStr = String.join(", ", selection.selectedTerms());

        StringBuilder sb = new StringBuilder();
        sb.append("linked tables=[").append(tablesStr).append("] terms=[").append(termsStr).append("] mode=")
                .append(selection.mode().name());
        if (selection.mode() == SelectionMode.COMPACT) {
            sb.append(" degraded=true");
        }
        return sb.toString();
    }

    private static String normalizeQuestion(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static boolean matchesWord(String text, String word) {
        if (text == null || text.isBlank() || word == null || word.isBlank()) {
            return false;
        }
        Pattern p = Pattern.compile("\\b" + Pattern.quote(word) + "\\b", Pattern.CASE_INSENSITIVE);
        return p.matcher(text).find();
    }

    private static boolean termMentionsTable(String definition, String tableName) {
        if (definition == null || definition.isBlank() || tableName == null || tableName.isBlank()) {
            return false;
        }
        return matchesWord(definition, tableName);
    }

    private static int countConnectedSelected(String bridge, Set<String> selected, Map<String, Set<String>> adjacency) {
        int count = 0;
        for (String neighbor : adjacency.getOrDefault(bridge, Set.of())) {
            if (selected.contains(neighbor)) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasDenseColHit(String table, Set<String> denseColumns) {
        for (String dc : denseColumns) {
            if (dc.startsWith(table + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNamedByAnyTerm(String table, Set<String> terms, SemanticModel model) {
        for (SemanticBusinessTerm t : model.businessTerms()) {
            if (terms.contains(t.term()) && termMentionsTable(t.definition(), table)) {
                return true;
            }
        }
        return false;
    }

    private static double maxColumnScore(String table, Map<String, Double> scores, SemanticModel model) {
        double max = 0.0;
        Optional<SemanticTable> tbl = model.findTable(table);
        if (tbl.isPresent()) {
            for (SemanticColumn c : tbl.get().columns()) {
                String id = SchemaFragmentFactory.buildId(model.catalog().trim(), SchemaFragmentKind.COLUMN, table,
                        c.name(), "-");
                max = Math.max(max, scores.getOrDefault(id, 0.0));
            }
        }
        return max;
    }

    public static Set<String> matchKeywordTables(SemanticModel model, String question, String interpretedQuestion) {
        String qCombined = (question + " " + (interpretedQuestion != null ? interpretedQuestion : ""))
                .toLowerCase(Locale.ROOT);
        Set<String> keywordTables = new LinkedHashSet<>();
        for (SemanticTable table : model.tables()) {
            boolean matched = qCombined.contains(table.name().toLowerCase(Locale.ROOT));
            if (!matched) {
                for (String syn : table.synonyms()) {
                    if (qCombined.contains(syn.toLowerCase(Locale.ROOT))) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                keywordTables.add(table.name());
            }
        }
        return keywordTables;
    }

    public static List<String> matchKeywordTerms(SemanticModel model, String question, String interpretedQuestion) {
        String qCombined = (question + " " + (interpretedQuestion != null ? interpretedQuestion : ""))
                .toLowerCase(Locale.ROOT);
        List<String> keywordTerms = new ArrayList<>();
        for (SemanticBusinessTerm term : model.businessTerms()) {
            boolean matched = qCombined.contains(term.term().toLowerCase(Locale.ROOT));
            if (!matched) {
                for (String syn : term.synonyms()) {
                    if (qCombined.contains(syn.toLowerCase(Locale.ROOT))) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                keywordTerms.add(term.term());
            }
        }
        return keywordTerms;
    }

    private static Set<String> findJoinKeyColumns(SemanticModel model, Set<String> expandedTables) {
        Set<String> joinCols = new HashSet<>();
        for (SemanticTable table : model.tables()) {
            if (!expandedTables.contains(table.name())) {
                continue;
            }
            for (SemanticJoin join : table.joins()) {
                if (!expandedTables.contains(join.to())) {
                    continue;
                }
                Matcher matcher = QUALIFIED_COLUMN_PATTERN.matcher(join.on());
                while (matcher.find()) {
                    String tbl = matcher.group(1);
                    String col = matcher.group(2);
                    if (expandedTables.contains(tbl)) {
                        joinCols.add(tbl + "." + col);
                    }
                }
            }
        }
        return joinCols;
    }
}
