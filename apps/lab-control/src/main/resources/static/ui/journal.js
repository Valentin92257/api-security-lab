import {button, el, field, link, modes, pagination, placeholder, problem, select, trialHref, uuid} from "./dom.js";
import {fetchRelatedSteps, relatedRequestIds} from "./report-data.js";
import {stepsTable} from "./steps-table.js";

export function journal({api, notify, signal}, id, query) {
    const requestedMode = query.get("mode");
    const incident = query.get("incident");
    const caseId = query.get("case");
    const relation = incident ? {kind: "incident", id: incident} : caseId ? {kind: "case", id: caseId} : null;
    const mode = select("steps-mode", [["", "Все режимы"], ...modes.map(value => [value, value])]);
    const requestId = el("input", {
        id: "steps-request-id", type: "text", maxlength: "36", autocomplete: "off",
        spellcheck: "false", "aria-describedby": "steps-filter-error",
    });
    const initialRequestId = query.get("requestId") ?? "";
    if (uuid.test(initialRequestId)) requestId.value = initialRequestId;
    mode.value = modes.includes(requestedMode) ? requestedMode : "";
    mode.disabled = Boolean(relation);
    const size = select("steps-size", [["20", "20"], ["100", "100"]]);
    const filterError = el("p", {id: "steps-filter-error", class: "field-error", role: "alert"});
    const filters = el("form", {class: "filter-row"}, field("Режим", mode),
        field("Request ID", requestId),
        el("button", {class: "button", type: "submit"}, "Найти"),
        field("Строк на странице", size));
    const alert = el("div", null);
    const data = el("div", null, placeholder("Загружаем журнал…", true));
    const pages = pagination("Страницы журнала", newOffset => {
        offset = newOffset;
        void load();
    });
    const element = el("section", {class: "section", "aria-labelledby": "journal-title"},
        el("h2", {id: "journal-title", tabindex: "-1"}, "Журнал шагов"),
        relation ? el("p", {class: "scope-line"}, relation.kind === "case" ? "Кейс " : "Инцидент ",
            el("code", null, relation.id), " ", link("Весь журнал", trialHref(id) + "#journal-title")) : null,
        filters, filterError, alert, data, pages.element);

    let offset = 0;
    let total = 0;
    let limit = 20;
    let selectedMode = mode.value;
    let selectedRequestId = requestId.value.toLowerCase();
    let relatedIds;
    let allRelated;
    let current;
    let loadedKey = null;
    let queued = false;
    pages.update(offset, limit, total);

    filters.addEventListener("submit", event => {
        event.preventDefault();
        const value = requestId.value.trim();
        if (value && !uuid.test(value)) {
            filterError.textContent = "Укажите Request ID в формате UUID.";
            requestId.setAttribute("aria-invalid", "true");
            requestId.focus();
            return;
        }
        filterError.textContent = "";
        requestId.removeAttribute("aria-invalid");
        selectedRequestId = value.toLowerCase();
        selectedMode = mode.value;
        offset = 0;
        void load();
    });

    mode.addEventListener("change", () => filters.requestSubmit());
    size.addEventListener("change", () => {
        limit = Number(size.value);
        offset = 0;
        void load();
    });

    async function load(passive = false) {
        if (passive && current) {
            queued = true;
            return;
        }
        current?.abort();
        const local = new AbortController();
        current = local;
        const requestSignal = AbortSignal.any([signal, local.signal]);

        if (!passive) {
            alert.replaceChildren();
            if (loadedKey === null) {
                data.replaceChildren(placeholder("Загружаем журнал…", true));
                pages.update(offset, limit, total, true);
            }
        }
        data.setAttribute("aria-busy", "true");

        try {
            const page = await loadPage(requestSignal);
            if (requestSignal.aborted) return;
            total = page.total;
            const key = JSON.stringify(page.items);
            if (key !== loadedKey) {
                const focusedRequest = data.contains(document.activeElement) ? document.activeElement.dataset.copyId : null;
                const scroller = passive ? data.querySelector(".table-scroll") : null;
                const scroll = scroller ? {left: scroller.scrollLeft, top: scroller.scrollTop} : null;
                const built = stepsTable(page.items, (value, identifier) => {
                    const copy = button("Копировать", () => copyId(value, identifier), "copy-button");
                    copy.dataset.copyId = value;
                    copy.setAttribute("aria-label", "Копировать Request ID " + value);
                    return copy;
                });
                data.replaceChildren(built ?? placeholder(offset
                    ? "На этой странице шагов нет."
                    : "Нет шагов для выбранного фильтра."));
                if (focusedRequest) {
                    data.querySelector('[data-copy-id="' + CSS.escape(focusedRequest) + '"]')?.focus({preventScroll: true});
                }
                if (scroll) {
                    const next = data.querySelector(".table-scroll");
                    if (next) {
                        next.scrollLeft = scroll.left;
                        next.scrollTop = scroll.top;
                    }
                }
                loadedKey = key;
            }
            alert.replaceChildren();
        } catch (error) {
            if (requestSignal.aborted) return;
            if (loadedKey === null) data.replaceChildren();
            alert.replaceChildren(problem(error, () => load(loadedKey !== null)));
        } finally {
            if (current === local) {
                current = null;
                data.removeAttribute("aria-busy");
            }
            if (!requestSignal.aborted) pages.update(offset, limit, total);
            if (queued && !signal.aborted) {
                queued = false;
                void load(true);
            }
        }
    }

    async function loadPage(requestSignal) {
        const params = {limit, offset, mode: selectedMode, requestIds: selectedRequestId ? [selectedRequestId] : []};
        if (!relation) return api.steps(id, params, requestSignal);
        if (!selectedMode) throw new Error("У связанного журнала отсутствует режим прогона");

        if (!relatedIds) {
            const report = await api.report(id, requestSignal);
            requestSignal.throwIfAborted();
            relatedIds = relatedRequestIds(report, selectedMode, relation);
        }
        params.requestIds = selectedRequestId ? relatedIds.filter(value => value === selectedRequestId) : relatedIds;
        if (!params.requestIds.length) return {items: [], total: 0};
        if (params.requestIds.length <= 100) return api.steps(id, params, requestSignal);

        if (!allRelated) {
            const items = await fetchRelatedSteps(api, id, selectedMode, params.requestIds, requestSignal);
            requestSignal.throwIfAborted();
            allRelated = items;
        }
        return {items: allRelated.slice(params.offset, params.offset + params.limit), total: allRelated.length};
    }

    async function copyId(value, identifier) {
        try {
            await navigator.clipboard.writeText(value);
            if (!signal.aborted) notify("Request ID скопирован");
        } catch {
            if (signal.aborted) return;
            const selection = window.getSelection();
            const range = document.createRange();
            range.selectNodeContents(identifier);
            selection?.removeAllRanges();
            selection?.addRange(range);
            notify("Request ID выделен для копирования");
        }
    }

    return {element, refresh: () => load(true)};
}
