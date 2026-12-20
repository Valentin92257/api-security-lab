import assert from "node:assert/strict";
import test from "node:test";
import {exampleRuns, lessons} from "../../main/resources/static/ui/learning-data.js";
import {effectTransitions, pairCases, runMetrics} from "../../main/resources/static/ui/report-data.js";

const steps = lessons.flatMap(lesson => [...lesson.steps, ...(lesson.benign?.steps ?? [])].flat());

test("pairs both modes with a reason and a journal for every lesson", () => {
    for (const lesson of lessons) {
        for (const field of ["effects", "gateway", "detection", "reasons", "steps"]) {
            assert.equal(lesson[field].length, 2, lesson.family + " " + field);
        }
        for (const mode of lesson.steps) assert.ok(mode.length > 0, lesson.family);
    }
    assert.equal(new Set(steps.map(step => step.requestId)).size, steps.length);
});

test("links every example case to its steps and keeps the pair consistent", () => {
    const known = new Set(steps.map(step => step.requestId));
    const [vulnerable, protectedRun] = exampleRuns;
    for (const run of exampleRuns) {
        const ids = run.cases.map(item => item.caseId);
        assert.equal(new Set(ids).size, ids.length);
        for (const item of run.cases) {
            assert.ok(item.requestIds.length > 0, item.caseId);
            for (const requestId of item.requestIds) assert.ok(known.has(requestId), requestId);
        }
    }
    for (const item of vulnerable.cases) {
        const twin = protectedRun.cases.find(candidate => candidate.caseId === item.caseId);
        assert.equal(twin.family, item.family);
        assert.equal(twin.label, item.label);
    }
});

test("covers detection without effect, a false positive on ordinary traffic and missing data", () => {
    const transitions = effectTransitions(pairCases(exampleRuns));
    assert.ok(transitions.comparable > 0);
    assert.ok(transitions.detectedWithoutEffect > 0);
    assert.ok(transitions.incomplete > 0);

    const ordinary = exampleRuns.flatMap(run => run.cases.filter(item => item.label === "BENIGN"));
    assert.ok(ordinary.some(item => item.detection === "FALSE_POSITIVE"));
    assert.ok(lessons.some(lesson => lesson.missing?.some(Boolean)));

    const [vulnerable, protectedRun] = exampleRuns.map(runMetrics);
    assert.deepEqual(vulnerable.fpr, {count: 1, total: 1});
    assert.deepEqual(protectedRun.fpr, {count: 0, total: 1});
});
