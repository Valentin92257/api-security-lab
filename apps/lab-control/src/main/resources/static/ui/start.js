import {badge, button, el, field, hint, link, placeholder, problem, time, trialHref, trialName, uuid} from "./dom.js";
import {lessons} from "./learning-data.js";
import {activeTrial, conflictMessage, isKeyConflict, maxNameLength, resolveBase, startRequest, toLocalInput, validateStart} from "./start-data.js";

const lessonByFamily = new Map(lessons.map(lesson => [lesson.family, lesson]));

export function showStart(view, query) {
    const {api, root, signal} = view;
    const source = query.get("from");
    document.title = "Новая проверка | API Security Lab";
    const data = el("div");
    root.append(el("div", {class: "breadcrumb"}, link("История", "/")),
        el("h1", {class: "page-title"}, "Новая проверка"),
        el("p", {class: "page-lead"}, "Проверка выполняется в двух режимах: сначала VULNERABLE, затем PROTECTED. Выбранные семейства, seed и версия данных фиксируются в отчёте.",
            hint("Режимы проверки",
                "VULNERABLE - стенд без защиты, PROTECTED - с защитой. Проверка проходит сначала в одном режиме, потом в другом, на одних и тех же данных.",
                "Разница результатов показывает, что изменила защита.")),
        data);
    load();

    async function load() {
        data.replaceChildren(placeholder("Загружаем каталог проверок…", true));
        try {
            const [scenarios, page, trial] = await Promise.all([
                api.scenarios(signal),
                api.trials(20, 0, signal),
                source && uuid.test(source) ? api.trial(source, signal) : null,
            ]);
            if (signal.aborted) return;
            data.replaceChildren(form(view, {scenarios, busy: activeTrial(page.items), trial}));
        } catch (error) {
            if (!signal.aborted) data.replaceChildren(problem(error, load));
        }
    }
}

function form(view, {scenarios, busy, trial}) {
    const {api, signal, notify, navigate} = view;
    const original = trial
        ? {families: trial.families, name: trial.name ?? "", seed: String(trial.seed), base: trial.businessTimeBase ?? ""}
        : {families: [], name: "", seed: "", base: ""};

    const options = scenarios.map(family => {
        const input = el("input", {type: "checkbox", value: family});
        input.checked = original.families.includes(family);
        const lesson = lessonByFamily.get(family);
        return [family, input, el("label", {class: "family-tile"},
            input,
            el("span", {class: "family-tile-code"}, family),
            el("span", {class: "family-tile-name"}, lesson?.name ?? family),
            lesson ? el("span", {class: "family-tile-rule", "aria-hidden": "true"}, lesson.rule) : null)];
    });
    const name = el("input", {id: "trial-name", type: "text", maxlength: String(maxNameLength),
        autocomplete: "off", "aria-describedby": "trial-name-error"});
    const seed = el("input", {id: "trial-seed", type: "text", inputmode: "numeric", autocomplete: "off",
        spellcheck: "false", placeholder: "Выберет Control", "aria-describedby": "trial-seed-error"});
    const base = el("input", {id: "trial-base", type: "datetime-local",
        "aria-describedby": "trial-base-hint trial-base-error"});
    name.value = original.name;
    seed.value = original.seed;
    base.value = toLocalInput(original.base);

    const errors = {
        families: el("p", {id: "trial-families-error", class: "field-error", role: "alert"}),
        name: el("p", {id: "trial-name-error", class: "field-error", role: "alert"}),
        seed: el("p", {id: "trial-seed-error", class: "field-error", role: "alert"}),
        businessTimeBase: el("p", {id: "trial-base-error", class: "field-error", role: "alert"}),
    };
    const controls = {families: options[0]?.[1], name, seed, businessTimeBase: base};
    const submit = el("button", {type: "submit", class: "button primary"}, "Запустить проверку");
    const failure = el("div", {class: "start-failure"});
    const slot = el("div", {class: "slot-note"});
    const summary = el("dl", {class: "detail-fields"});
    const slotHint = hint("Слот",
        "На стенде одновременно выполняется только одна проверка.",
        "Пока она идёт, запустить новую нельзя: дождитесь завершения или отмените её.");
    let occupied = busy;
    let submitting = false;
    let attempt = null;

    const selectAll = button("Выбрать все", () => setAll(true), "quiet-button");
    const clearAll = button("Снять всё", () => setAll(false), "quiet-button");
    const count = el("p", {class: "family-count", "aria-live": "polite"});
    const families = el("fieldset", {class: "family-field", "aria-describedby": "trial-families-error"},
        el("legend", null, "Семейства атак"),
        el("div", {class: "family-head"}, count,
            scenarios.length > 1 ? el("div", {class: "family-actions"}, selectAll, clearAll) : null),
        el("div", {class: "family-options"}, ...options.map(([, , label]) => label)),
        errors.families);
    const fields = el("div", {class: "start-fields"},
        field("Название", name, errors.name,
            hint("Название",
                "Показывается в истории и в заголовке проверки вместо идентификатора.",
                "Пусто - в списке покажется идентификатор проверки.")),
        field("Seed", seed, errors.seed,
            hint("Seed",
                "Число, от которого зависит генератор тестовых данных: пользователи и пароли, товары, заказы, список попыток входа.",
                "Другое число - другие данные и другая последовательность шагов. То же число с теми же семействами и версией данных даёт тот же прогон.",
                "Пусто - Control выберет число сам и покажет его в проверке.")),
        field("Версия данных", base, el("div", null,
            el("p", {id: "trial-base-hint", class: "muted"}, "Необязательно. Пусто - Control возьмёт время создания."),
            errors.businessTimeBase),
            hint("Версия данных",
                "Момент времени, относительно которого создаются заказы. Вместе с seed задаёт тестовые данные.",
                "Другой момент - другие заказы, даже при том же seed. При повторе поле заполняется из исходной проверки, чтобы данные совпали.",
                "Пусто - Control возьмёт время создания проверки.")));

    const element = el("div", null,
        trial ? el("p", {class: "report-note start-note"}, "Повтор проверки ", link(trialName(trial), trialHref(trial.trialId)),
            " от ", time(trial.createdAt), ". Те же семейства, seed и версия данных дают те же тестовые данные и ту же последовательность шагов.") : null,
        el("div", {class: "start-layout"},
            el("div", {class: "start-main"},
                failure,
                el("form", {class: "start-form", method: "post", novalidate: ""},
                    families,
                    fields,
                    el("div", {class: "button-row start-actions"}, submit, link("Отмена", "/", "button")))),
            el("aside", {class: "start-summary", "aria-label": "Состав проверки"},
                el("h2", null, "Состав проверки"), summary, slot)));

    element.addEventListener("change", update);
    element.addEventListener("input", update);
    element.querySelector("form").addEventListener("submit", submitForm);
    update();

    function read() {
        return {
            families: options.filter(([, input]) => input.checked).map(([family]) => family),
            name: name.value,
            seed: seed.value,
            businessTimeBase: base.value,
            originalBase: original.base,
        };
    }

    function setAll(checked) {
        for (const [, input] of options) input.checked = checked;
        update();
    }

    function update() {
        const values = read();
        count.textContent = "Выбрано " + values.families.length + " из " + options.length;
        summary.replaceChildren(
            definition("Семейства", values.families.length ? values.families.join(", ") : "Не выбраны"),
            definition("Seed", values.seed.trim() ? values.seed.trim() : "Выберет Control"),
            definition("Версия данных", describeBase(values)),
            definition("Слот", occupied ? badge("Занят", "active") : badge("Свободен", "okay"), slotHint));
        slot.replaceChildren(occupied
            ? el("p", {class: "report-note"}, "Слот занят: выполняется проверка ", link(trialName(occupied), trialHref(occupied.trialId)),
                ". Запуск станет доступен после её завершения.")
            : "");
        submit.disabled = submitting || Boolean(occupied);
        submit.textContent = submitting ? "Запускаем…" : "Запустить проверку";
    }

    function describeBase(values) {
        if (!values.businessTimeBase) return "Время создания (Control)";
        const resolved = resolveBase(values);
        return resolved ? time(resolved) : "Некорректное значение";
    }

    function showErrors(found) {
        for (const [key, element] of Object.entries(errors)) {
            element.textContent = found[key] ?? "";
            controls[key]?.toggleAttribute("aria-invalid", Boolean(found[key]));
        }
        const first = Object.keys(found)[0];
        if (first) controls[first]?.focus();
    }

    async function submitForm(event) {
        event.preventDefault();
        if (submitting) return;
        const values = read();
        const found = validateStart(values, scenarios);
        showErrors(found);
        if (Object.keys(found).length) return;

        const body = startRequest(values);
        const signature = JSON.stringify(body);
        if (!attempt || attempt.signature !== signature) attempt = {key: crypto.randomUUID(), signature};
        submitting = true;
        failure.replaceChildren();
        update();

        try {
            const {trial: created, replayed} = await api.start(body, attempt.key, signal);
            if (signal.aborted) return;
            attempt = null;
            notify(replayed ? "Показано ранее созданное испытание" : "Проверка запущена");
            navigate(trialHref(created.trialId));
        } catch (error) {
            if (signal.aborted) return;
            if (error.status === 409) {
                failure.replaceChildren(problem(Object.assign(new Error(conflictMessage(error.message)),
                    {requestId: error.requestId})));
                if (!isKeyConflict(error.message)) await refreshSlot();
            } else {
                failure.replaceChildren(problem(error, () => element.querySelector("form").requestSubmit()));
            }
        } finally {
            if (!signal.aborted) {
                submitting = false;
                update();
            }
        }
    }

    async function refreshSlot() {
        try {
            occupied = activeTrial((await api.trials(20, 0, signal)).items);
        } catch {}
    }

    return element;
}

function definition(label, value, mark) {
    return el("div", null, el("dt", null, label, mark), el("dd", null, value));
}
