package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.nabehhq.nabeh.core.semantic.SemanticModel;

/**
 * Schema linker implementing keyword-only matching extracted from v1 planning rules. Emits FULL prompt when schema
 * table count is at or below the full-render threshold.
 */
public class KeywordSchemaLinker implements SchemaLinker {

    private final PlannerOptions options;

    public KeywordSchemaLinker() {
        this(PlannerOptions.DEFAULT);
    }

    public KeywordSchemaLinker(PlannerOptions options) {
        this.options = Objects.requireNonNull(options, "options must not be null");
    }

    @Override
    public SchemaLinkResult link(SchemaLinkRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        SemanticModel model = request.model();
        SchemaLinkMode mode = request.mode();

        SelectionMode targetMode;
        if (mode == SchemaLinkMode.NEVER) {
            targetMode = SelectionMode.FULL;
        } else if (mode == SchemaLinkMode.AUTO) {
            if (model.tables().size() <= options.fullRenderMaxTables()) {
                targetMode = SelectionMode.FULL;
            } else {
                targetMode = SelectionMode.COMPACT;
            }
        } else { // ALWAYS
            targetMode = SelectionMode.LINKED;
        }

        SchemaPromptSelection selection;
        String resultStatus;
        String planHint;

        if (targetMode == SelectionMode.FULL) {
            selection = SchemaPromptSelection.full(model);
            resultStatus = "ok";
            planHint = SchemaSelectionPlanner.buildPlanHint(model,
                    SchemaSelectionPlanner.matchKeywordTables(model, request.question(), request.interpretedQuestion()),
                    SchemaSelectionPlanner.matchKeywordTerms(model, request.question(), request.interpretedQuestion()));
        } else {
            SchemaSelectionPlanner.PlanInput planInput = new SchemaSelectionPlanner.PlanInput(model, request.question(),
                    request.interpretedQuestion(), request.historySql(), List.of(), // no dense hits
                    Map.of(), targetMode, options);
            selection = SchemaSelectionPlanner.plan(planInput);
            resultStatus = targetMode == SelectionMode.COMPACT ? "fallback" : "ok";
            planHint = SchemaSelectionPlanner.buildPlanHint(model, selection.selectedTableNames(),
                    selection.selectedTerms());
        }

        String summary = SchemaSelectionPlanner.buildSummary(selection);

        return new SchemaLinkResult(selection, planHint, summary, resultStatus);
    }

    public PlannerOptions options() {
        return options;
    }
}
