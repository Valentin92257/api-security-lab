import {button, el, iconButton, link, problem, trialHref} from "./dom.js";
import {collectJournal, exportDocument} from "./export-data.js";

const sectionLabels = [
    ["parameters", "Параметры запуска"],
    ["comparison", "Кейсы"],
    ["incidents", "Тревоги"],
    ["journal", "Журнал"],
];

export function stepsHref(id, mode, kind, key) {
    return trialHref(id) + "?" + new URLSearchParams({mode, [kind]: key}) + "#journal-title";
}

export function trialNavigation(view, id, current) {
    const base = trialHref(id);
    const items = [
        ["trial", base, "Ход и журнал"],
        ["report", base + "/report", "Разбор"],
        ["incidents", base + "/incidents", "Тревоги"],
    ].map(([name, href, label]) => {
        const item = link(label, href, "trial-tab");
        if (name === current) item.setAttribute("aria-current", "page");
        return item;
    });
    const exportButton = iconButton("download", "Скачать JSON", () => openExport(view, id, exportButton), "quiet");
    return el("nav", {class: "trial-nav", "aria-label": "Страницы прогона"},
        el("div", {class: "trial-tabs"}, ...items), exportButton);
}

function openExport(view, id, opener) {
    const {api, signal: pageSignal, notify} = view;
    const controller = new AbortController();
    const signal = AbortSignal.any([pageSignal, controller.signal]);
    const dialog = el("dialog", {class: "export-dialog", "aria-labelledby": "export-title"});
    const hint = el("p", {id: "export-report-status", class: "muted", role: "status"});
    const reportError = el("div", null);
    const feedback = el("div", null);
    const progressText = el("p", {class: "muted", role: "status"});
    const progress = el("progress", {hidden: "", "aria-label": "Выгрузка журнала"});
    const close = button("Закрыть", () => dialog.close());
    const submit = el("button", {type: "submit", class: "button primary"}, "Скачать JSON");
    const fields = el("fieldset", {class: "export-fields"}, el("legend", null, "Что положить в файл"));
    const checkbox = new Map();

    for (const [name, label] of sectionLabels) {
        const field = el("input", {type: "checkbox", name});
        if (name === "comparison" || name === "incidents") field.setAttribute("aria-describedby", hint.id);
        checkbox.set(name, field);
        fields.append(el("label", null, field, label));
    }
    checkbox.get("parameters").checked = true;
    const form = el("form", null, el("h2", {id: "export-title"}, "Скачать результаты"), fields, hint, reportError,
        feedback, progressText, progress, el("div", {class: "button-row dialog-actions"}, close, submit));
    dialog.append(form);
    opener.closest("main").append(dialog);

    let busy = false;
    let report = null;
    let reportStatus = "Проверяем, готов ли отчёт...";
    let timer;

    dialog.addEventListener("close", () => {
        controller.abort();
        clearTimeout(timer);
        dialog.remove();
        if (!pageSignal.aborted) opener.focus({preventScroll: true});
    }, {once: true});
    pageSignal.addEventListener("abort", () => dialog.close(), {once: true, signal: controller.signal});
    fields.addEventListener("change", update);

    form.addEventListener("submit", async event => {
        event.preventDefault();
        const sections = new Set([...checkbox].filter(([, field]) => field.checked && !field.disabled).map(([name]) => name));
        if (busy || sections.size === 0) return;
        busy = true;
        feedback.replaceChildren();
        progress.hidden = true;
        progressText.textContent = "";
        update();
        try {
            const trial = sections.has("parameters") ? await api.trial(id, signal) : null;
            const steps = sections.has("journal") ? await collectJournal(api, id, signal, updateProgress) : null;
            signal.throwIfAborted();
            const payload = exportDocument(sections, {trial, report, steps});
            download(payload, id);
            dialog.close();
            notify("Файл скачан");
        } catch (error) {
            if (!signal.aborted) feedback.replaceChildren(problem(error));
        } finally {
            busy = false;
            if (!signal.aborted) update();
        }
    });

    dialog.showModal();
    update();
    void readReport();

    function update() {
        for (const [name, field] of checkbox) {
            field.disabled = busy || (!report && (name === "comparison" || name === "incidents"));
        }
        if (hint.textContent !== reportStatus) hint.textContent = reportStatus;
        hint.hidden = !reportStatus;
        submit.disabled = busy || ![...checkbox.values()].some(field => field.checked && !field.disabled);
        submit.textContent = busy ? "Готовим файл..." : "Скачать JSON";
    }

    function updateProgress(done, total) {
        progressText.textContent = "Запросы: " + done + " из " + total;
        progress.hidden = total === 0;
        progress.max = total || 1;
        progress.value = done;
    }

    async function readReport() {
        try {
            report = await api.report(id, signal);
            reportStatus = "";
        } catch (error) {
            if (signal.aborted) return;
            if (error.status === 409) {
                reportStatus = "Кейсы и тревоги появятся, когда будет готов отчёт.";
                timer = setTimeout(readReport, 2000);
            } else {
                reportStatus = "Кейсы и тревоги недоступны.";
                reportError.replaceChildren(problem(error, () => {
                    reportError.replaceChildren();
                    reportStatus = "Проверяем, готов ли отчёт...";
                    update();
                    void readReport();
                }));
            }
        }
        if (!signal.aborted) update();
    }
}

function download(payload, id) {
    const file = new Blob([JSON.stringify(payload, null, 2)], {type: "application/json"});
    const url = URL.createObjectURL(file);
    const downloadLink = el("a", {hidden: "", href: url, download: "trial-" + id + ".json"});
    document.body.append(downloadLink);
    downloadLink.click();
    downloadLink.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
}
