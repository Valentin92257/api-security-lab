import {button, el, link, pagination, placeholder, problem, row, stateBadge, table, time, trialHref, trialName} from "./dom.js";

const limit = 20;
const countFormat = new Intl.NumberFormat("ru-RU");

export function showHistory({api, root, signal, notify}) {
    document.title = "История проверок | API Security Lab";
    const data = el("div", {class: "history-results"});
    const count = el("span", {class: "history-count numbers", hidden: ""});
    const reload = button("Обновить", () => load(currentOffset, true));
    let currentOffset = 0;
    let total = 0;
    let loading = false;

    const pages = pagination("Страницы истории", load);
    pages.update(0, limit, 0);
    root.append(el("header", {class: "workspace-heading"},
        el("div", {class: "workspace-title"}, el("h1", {class: "page-title"}, "История проверок"), count),
        reload), data, pages.element);
    void load(0);

    async function load(offset, manual = false) {
        if (loading || signal.aborted) return;
        loading = true;
        reload.setAttribute("aria-disabled", "true");
        data.setAttribute("aria-busy", "true");
        pages.update(offset, limit, total, true);
        data.replaceChildren(placeholder("Загружаем историю…", true));
        try {
            const page = await api.trials(limit, offset, signal);
            if (signal.aborted) return;
            currentOffset = offset;
            total = page.total;
            count.hidden = total === 0;
            count.textContent = "Всего " + countFormat.format(total);
            const results = page.items.map(trial => row(
                link(trialName(trial), trialHref(trial.trialId), "link table-link"),
                stateBadge(trial.state),
                time(trial.createdAt),
                trial.families.join(", "),
                el("code", null, trial.seed),
                el("span", {class: "numbers"}, trial.finishedSteps + " / " + trial.plannedSteps),
                trial.error || "—",
                link("Повторить", "/new?from=" + encodeURIComponent(trial.trialId)),
            ));
            data.replaceChildren(results.length
                ? table("История проверок", ["Проверка", "Состояние", "Создана", "Семейства", "Seed", "Шаги", "Ошибка", "Повтор"], results, "history-table")
                : offset === 0 ? emptyHistory() : placeholder("На этой странице проверок нет."));
            if (manual) notify("История обновлена");
        } catch (error) {
            if (!signal.aborted) data.replaceChildren(problem(error, () => load(offset, manual)));
        } finally {
            loading = false;
            if (!signal.aborted) {
                reload.removeAttribute("aria-disabled");
                data.removeAttribute("aria-busy");
                pages.update(offset, limit, total);
            }
        }
    }
}

function emptyHistory() {
    const track = () => el("div", {class: "empty-track"},
        el("span", {class: "empty-track-point"}), el("span", {class: "empty-track-line"}));
    return el("section", {class: "history-empty"},
        el("div", {class: "empty-copy"},
            el("h2", null, "В истории пока нет проверок."),
            el("p", null, "Здесь появятся сохранённые испытания. Из записи можно открыть журнал, сравнение режимов и инциденты."),
            link("Открыть учебный разбор", "/learn", "button primary")),
        el("div", {class: "empty-art", "aria-hidden": "true"}, track(), track()));
}
