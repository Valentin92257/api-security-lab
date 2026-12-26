const parameterFields = ["trialId", "name", "families", "seed", "businessTimeBase", "createdAt", "state"];
const caseFields = ["caseId", "episodeId", "family", "label", "effect", "gatewayDecision", "detection", "reason", "requestIds"];
const incidentFields = ["incidentId", "family", "detectedAt", "requestIds", "description"];
const assessmentFields = ["verdict", "matchedEpisodeIds", "reason"];
const stepFields = ["requestId", "runId", "mode", "startedAt", "method", "route", "status", "outcome", "durationMillis"];

export function exportDocument(sections, {trial, report, steps}) {
    const document = {};
    if (sections.has("parameters")) document.parameters = fields(trial, parameterFields);
    if (sections.has("comparison")) document.comparison = report.runs.map(run => ({
        ...fields(run, ["runId", "mode"]), cases: run.cases.map(item => fields(item, caseFields)),
    }));
    if (sections.has("incidents")) document.incidents = report.runs.map(run => ({
        ...fields(run, ["runId", "mode"]),
        incidents: Array.isArray(run.incidents) ? run.incidents.map(item => ({
            ...fields(item, assessmentFields), incident: fields(item.incident, incidentFields),
        })) : null,
    }));
    if (sections.has("journal")) document.journal = steps.map(item => fields(item, stepFields));
    return document;
}

function fields(source, keys) {
    const data = {};
    for (const key of keys) {
        if (!Object.hasOwn(source, key)) continue;
        const value = source[key];
        if (Array.isArray(value)) data[key] = value.filter(item => typeof item === "string");
        else if (value === null || ["string", "number", "boolean"].includes(typeof value)) data[key] = value;
    }
    return data;
}

export async function collectJournal(api, id, signal, onProgress) {
    const size = 100;
    let page = await api.steps(id, {limit: size, offset: 0}, signal);
    const target = page.total;
    if (target > 100000 + size) throw new Error("Журнал превышает лимит выгрузки Control");
    const items = [];

    for (;;) {
        const remainder = target - items.length;
        items.push(...page.items.slice(0, remainder));
        onProgress(items.length, target);
        if (items.length >= target) return items;
        if (page.items.length < size) throw new Error("Control вернул неполную страницу журнала");
        page = await api.steps(id, {limit: size, offset: items.length}, signal);
    }
}
