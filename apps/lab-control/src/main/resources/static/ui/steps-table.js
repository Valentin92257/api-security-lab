import {el, row, table, time} from "./dom.js";

const columns = ["Начало", "Режим", "Запрос", "HTTP", "Итог", "Длительность", "Request ID"];

export function stepsTable(steps, copyControl) {
    const rows = steps.map(step => {
        const identifier = el("code", null, step.requestId);
        return row(time(step.startedAt), step.mode,
            el("code", {class: "http-route"}, el("strong", null, step.method), " ", step.route),
            el("code", null, step.status ?? ""), el("code", null, step.outcome),
            el("span", {class: "numbers"}, step.durationMillis + " мс"),
            el("span", {class: "request-id"}, identifier, copyControl?.(step.requestId, identifier)));
    });
    return rows.length ? table("Журнал шагов", columns, rows, "steps-table") : null;
}
