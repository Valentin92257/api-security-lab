import {button, el, field, link, loader, problem, time, trialHref, trialName, uuid} from "./dom.js";
import {term} from "./glossary.js";
import {familyIcons, icon} from "./icons.js";
import {lessons} from "./learning-data.js";
import {activeTrial, conflictMessage, isKeyConflict, maxNameLength, startRequest, toLocalInput, validateStart} from "./start-data.js";

const lessonByFamily = new Map(lessons.map(lesson => [lesson.family, lesson]));

export function showStart(view, query) {
    const {api, root, signal} = view;
    const source = query.get("from");
    document.title = "Новый прогон | API Security Lab";
    const data = el("div");
    root.append(el("p", {class: "crumbs"}, link("Прогоны", "/")),
        el("header", {class: "page-head"}, el("h1", null, "Новый прогон"),
            el("p", {class: "lead"}, "Стенд отправит одни и те же запросы сначала в ", term("open", "магазин без защиты"),
                ", потом в ", term("shut", "магазин с защитой"), ". Вам останется сравнить результаты.")), data);
    return load();

    async function load() {
        data.replaceChildren(loader("Загружаем список атак..."));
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
        : {families: [...scenarios], name: "", seed: "", base: ""};

    const options = scenarios.map(family => {
        const input = el("input", {type: "checkbox", value: family, "aria-describedby": "trial-families-error"});
        input.checked = original.families.includes(family);
        const lesson = lessonByFamily.get(family);
        return [family, input, el("label", {class: "attack-option"}, input, el("span", {class: "course-icon"}, icon(familyIcons[family])),
            el("span", {class: "course-text"}, el("strong", null, lesson?.name ?? family), lesson ? el("span", null, lesson.rule) : null),
            el("span", {class: "attack-tick", "aria-hidden": "true"}, icon("check")))];
    });
    const name = el("input", {id: "trial-name", type: "text", maxlength: maxNameLength, autocomplete: "off",
        placeholder: "Например, после правки корзины", "aria-describedby": "trial-name-error"});
    const seed = el("input", {id: "trial-seed", type: "text", inputmode: "numeric", autocomplete: "off",
        spellcheck: "false", placeholder: "Стенд выберет сам", "aria-describedby": "trial-seed-error"});
    const base = el("input", {id: "trial-base", type: "datetime-local", "aria-describedby": "trial-base-error"});
    name.value = original.name;
    seed.value = original.seed;
    base.value = toLocalInput(original.base);

    const error = id => el("p", {id, class: "field-error", role: "alert"});
    const errors = {
        families: error("trial-families-error"), name: error("trial-name-error"),
        seed: error("trial-seed-error"), businessTimeBase: error("trial-base-error"),
    };
    const controls = {families: options[0]?.[1], name, seed, businessTimeBase: base};
    const submit = el("button", {type: "submit", class: "button primary large"}, "Запустить прогон");
    const failure = el("div");
    const slot = el("p", {class: "scope", role: "status"});
    const toggle = button("", () => {
        const every = options.every(([, input]) => input.checked);
        for (const [, input] of options) input.checked = !every;
        update();
    }, "quiet");
    const exact = el("details", {class: "fold", open: Boolean(trial)}, el("summary", null, "Точное повторение данных"),
        el("p", {class: "muted"}, "Нужно, чтобы повторить прогон в точности. Обычно можно не заполнять."),
        el("div", {class: "form-pair"},
            field("Seed", seed, errors.seed, term("seed", "что это")), field("Дата данных", base, errors.businessTimeBase, term("base", "что это"))));
    let occupied = busy;
    let submitting = false;
    let attempt = null;

    const element = el("form", {class: "start", method: "post", novalidate: true},
        trial ? el("p", {class: "scope"}, "Повтор прогона ", link(trialName(trial), trialHref(trial.trialId)), " от ", time(trial.createdAt),
            ". Если ничего не менять, данные и порядок запросов будут теми же.") : null,
        failure,
        el("fieldset", null, el("legend", null, "Что проверить"), el("div", {class: "attack-options"}, ...options.map(([, , label]) => label)),
            errors.families, scenarios.length > 1 ? toggle : null),
        field("Название", name, errors.name), exact,
        el("div", {class: "start-actions"}, submit, slot));

    element.addEventListener("change", update);
    element.addEventListener("submit", submitForm);
    update();
    return element;

    function read() {
        return {
            families: options.filter(([, input]) => input.checked).map(([family]) => family),
            name: name.value, seed: seed.value, businessTimeBase: base.value, originalBase: original.base,
        };
    }

    function update() {
        toggle.textContent = options.every(([, input]) => input.checked) ? "Снять все" : "Выбрать все";
        slot.replaceChildren(...(occupied ? ["Сейчас идёт ", link(trialName(occupied), trialHref(occupied.trialId)),
            ". Стенд выполняет ", term("slot", "один прогон за раз"), "."] : []));
        submit.disabled = submitting || Boolean(occupied);
        submit.textContent = submitting ? "Запускаем..." : "Запустить прогон";
    }

    function showErrors(found) {
        for (const [key, item] of Object.entries(errors)) {
            item.textContent = found[key] ?? "";
            controls[key]?.toggleAttribute("aria-invalid", Boolean(found[key]));
        }
        if (found.seed || found.businessTimeBase) exact.open = true;
        const first = Object.keys(found)[0];
        if (first) controls[first]?.focus();
    }

    async function submitForm(event) {
        event.preventDefault();
        if (submitting || occupied) return;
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
            notify(replayed ? "Такой прогон уже создан, открываем его" : "Прогон запущен");
            navigate(trialHref(created.trialId));
        } catch (cause) {
            if (signal.aborted) return;
            if (cause.status === 409) {
                failure.replaceChildren(problem(Object.assign(new Error(conflictMessage(cause.message)), {requestId: cause.requestId})));
                if (!isKeyConflict(cause.message)) await refreshSlot();
            } else {
                failure.replaceChildren(problem(cause, () => element.requestSubmit()));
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
        } catch {
            occupied = null;
        }
    }
}
