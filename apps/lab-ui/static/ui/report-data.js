const confirmedEffects = new Set(["EFFECT_OBSERVED", "EFFECT_NOT_OBSERVED"]);
const attackDetections = new Set(["DETECTED", "MISSED"]);
const benignDetections = new Set(["FALSE_POSITIVE", "CLEAN"]);

export const transitions = new Map([
    ["vulnerableOnly", "Эффект только в VULNERABLE"],
    ["both", "Эффект в обоих режимах"],
    ["protectedOnly", "Эффект только в PROTECTED"],
    ["absent", "Эффекта нет ни в одном режиме"],
    ["incomplete", "Неполные данные"],
    ["benign", "Обычный трафик"],
]);

export const verdictKeys = ["TRUE_POSITIVE", "FALSE_POSITIVE", "UNASSESSED"];

export function attackEffect(cases) {
    const assessed = cases.filter(item => item.label === "ATTACK" && confirmedEffects.has(item.effect));
    return {count: assessed.filter(item => item.effect === "EFFECT_OBSERVED").length, total: assessed.length};
}

export function runMetrics(run) {
    const episodes = new Map();
    for (const item of run.cases) {
        if (!episodes.has(item.episodeId)) episodes.set(item.episodeId, item);
    }

    const attack = [...episodes.values()].filter(item => item.label === "ATTACK" && attackDetections.has(item.detection));
    const benign = [...episodes.values()].filter(item => item.label === "BENIGN" && benignDetections.has(item.detection));
    const incomplete = run.cases.filter(item => !confirmedEffects.has(item.effect) || item.detection === "INCONCLUSIVE");
    const results = {
        asr: attackEffect(run.cases),
        incompleteCases: incomplete.length,
        incompleteEpisodes: episodes.size - attack.length - benign.length,
        precision: null,
        recall: null,
        fpr: null,
    };

    if (Array.isArray(run.incidents)) {
        const positives = run.incidents.filter(item => item.verdict === "TRUE_POSITIVE").length;
        const negatives = run.incidents.filter(item => item.verdict === "FALSE_POSITIVE").length;
        results.precision = {count: positives, total: positives + negatives};
        results.recall = {count: attack.filter(item => item.detection === "DETECTED").length, total: attack.length};
        results.fpr = {count: benign.filter(item => item.detection === "FALSE_POSITIVE").length, total: benign.length};
    }

    return results;
}

export function pairCases(runs) {
    const pairs = new Map();
    for (const run of runs) {
        for (const item of run.cases) {
            if (!pairs.has(item.caseId)) pairs.set(item.caseId, new Map());
            pairs.get(item.caseId).set(run.mode, item);
        }
    }
    return [...pairs.values()];
}

export function reportIncidents(report) {
    return report.runs.flatMap(run => (run.incidents ?? []).map(entry => ({
        ...entry, mode: run.mode, runId: run.runId,
    })));
}

export function relatedRequestIds(report, mode, relation) {
    const run = report.runs.find(item => item.mode === mode);
    const requestIds = relation.kind === "case"
        ? run?.cases.find(item => item.caseId === relation.id)?.requestIds
        : run?.incidents?.find(item => item.incident.incidentId === relation.id)?.incident.requestIds;
    if (!requestIds) throw new Error("Связанные шаги не найдены в отчёте");
    return [...new Set(requestIds)];
}

export async function fetchRelatedSteps(api, id, mode, requestIds, signal) {
    const items = [];
    const batches = [];
    for (let start = 0; start < requestIds.length; start += 100) {
        batches.push(requestIds.slice(start, start + 100));
    }
    for (let start = 0; start < batches.length; start += 4) {
        const pages = await Promise.all(batches.slice(start, start + 4).map(ids =>
            api.steps(id, {limit: 100, offset: 0, mode, requestIds: ids}, signal)));
        items.push(...pages.flatMap(page => page.items));
    }
    return items.sort((left, right) => Date.parse(left.startedAt) - Date.parse(right.startedAt)
        || submillisecond(left.startedAt) - submillisecond(right.startedAt)
        || left.requestId.localeCompare(right.requestId));
}

function submillisecond(time) {
    const fraction = time.match(/\.(\d+)/)?.[1] ?? "";
    return Number(fraction.padEnd(9, "0").slice(3, 9));
}

export function caseTransition(pair) {
    const vulnerable = pair.get("VULNERABLE");
    const guarded = pair.get("PROTECTED");
    if (vulnerable?.label !== "ATTACK" && guarded?.label !== "ATTACK") return "benign";

    if (vulnerable?.family !== guarded?.family
        || vulnerable?.label !== "ATTACK" || guarded?.label !== "ATTACK"
        || !confirmedEffects.has(vulnerable.effect) || !confirmedEffects.has(guarded.effect)) {
        return "incomplete";
    }

    const before = vulnerable.effect === "EFFECT_OBSERVED";
    const after = guarded.effect === "EFFECT_OBSERVED";
    return before ? (after ? "both" : "vulnerableOnly") : (after ? "protectedOnly" : "absent");
}

export function effectTransitions(pairs) {
    const groups = {vulnerableOnly: [], both: [], protectedOnly: [], absent: []};
    const findings = {groups, comparable: 0, incomplete: 0, passedWithoutEffect: 0, detectedWithoutEffect: 0};

    for (const pair of pairs) {
        const group = caseTransition(pair);
        if (group === "benign") continue;
        if (group === "incomplete") {
            findings.incomplete++;
            continue;
        }

        const guarded = pair.get("PROTECTED");
        groups[group].push(pair.get("VULNERABLE").caseId);
        findings.comparable++;

        if (group === "vulnerableOnly" || group === "absent") {
            if (guarded.gatewayDecision === "FORWARDED") findings.passedWithoutEffect++;
            if (guarded.detection === "DETECTED") findings.detectedWithoutEffect++;
        }
    }

    return findings;
}

export function verdictCounts(entries) {
    const counts = {TRUE_POSITIVE: 0, FALSE_POSITIVE: 0, UNASSESSED: 0};
    for (const entry of entries) {
        if (Object.hasOwn(counts, entry.verdict)) counts[entry.verdict]++;
    }
    return counts;
}
