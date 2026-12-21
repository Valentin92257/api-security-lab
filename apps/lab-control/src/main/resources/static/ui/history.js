import {el, link, pagination, placeholder, problem, row, stateBadge, table, time, trialHref, trialName} from "./dom.js";

const limit = 20;

export function showHistory({api, root, signal}) {
    document.title = "История проверок | API Security Lab";
    const data = el("div", null);
    let total = 0;
    const pages = pagination("Страницы истории", load);
    pages.update(0, limit, 0);
    root.append(el("h1", {class: "page-title"}, "История проверок"), data, pages.element);
    void load(0);

    async function load(offset) {
        pages.update(offset, limit, total, true);
        data.replaceChildren(placeholder("Загружаем историю…", true));
        try {
            const page = await api.trials(limit, offset, signal);
            if (signal.aborted) return;
            total = page.total;
            const results = page.items.map(trial => row(
                link(trialName(trial), trialHref(trial.trialId), "link table-link"),
                stateBadge(trial.state),
                time(trial.createdAt),
                trial.families.join(", "),
                el("code", null, trial.seed),
                el("span", {class: "numbers"}, trial.finishedSteps + " / " + trial.plannedSteps),
                trial.error || "—",
            ));
            data.replaceChildren(results.length
                ? table("История проверок", ["Проверка", "Состояние", "Создана", "Семейства", "Seed", "Шаги", "Ошибка"], results, "history-table")
                : placeholder(offset === 0 ? "В истории пока нет проверок." : "На этой странице проверок нет."));
        } catch (error) {
            if (signal.aborted) return;
            data.replaceChildren(problem(error, () => load(offset)));
        }
        pages.update(offset, limit, total);
    }
}
