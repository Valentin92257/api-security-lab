const origin = Date.parse("2026-10-23T12:00:00Z");
const at = second => new Date(origin + second * 1000).toISOString();
let sequence = 0;

function journal(mode, second, entries) {
    return entries.map(([method, route, status, outcome, durationMillis], index) => ({
        requestId: "00000000-0000-4000-8000-" + String(++sequence).padStart(12, "0"),
        mode,
        startedAt: at(second + index),
        method,
        route,
        status,
        outcome,
        durationMillis,
    }));
}

export const lessons = [
    {
        family: "BOLA",
        name: "Доступ к чужим объектам",
        rule: "Пользователь видит только те объекты, к которым у него есть доступ.",
        question: "Доказывает ли пропуск запроса через Gateway, что правило доступа нарушено?",
        answer: "Нет. Решение говорит, что запрос ушёл в приложение. Нужен отдельно подтверждённый эффект, например раскрытие данных объекта. Проверку прав выполняют для каждого объекта.",
        reference: "https://api-security.owasp.org/editions/2023/en/0xa1-broken-object-level-authorization/",
        effects: ["EFFECT_OBSERVED", "EFFECT_NOT_OBSERVED"],
        gateway: ["FORWARDED", "FORWARDED"],
        detection: ["DETECTED", "DETECTED"],
        reasons: [
            "Чужой заказ возвращён целиком, видны поля другого покупателя.",
            "Ответ 404, чужие поля отсутствуют.",
        ],
        steps: [
            journal("VULNERABLE", 0, [["GET", "/api/v1/orders/42", 200, "RESPONSE", 18]]),
            journal("PROTECTED", 60, [["GET", "/api/v1/orders/42", 404, "RESPONSE", 15]]),
        ],
        benign: {
            name: "Покупатель открывает свои заказы",
            note: "Обычный трафик в том же семействе. В уязвимом режиме Detector отметил серию чтений заказов, в защищённом тот же трафик сигнала не дал.",
            caseId: "Пример 6",
            effects: ["EFFECT_NOT_OBSERVED", "EFFECT_NOT_OBSERVED"],
            gateway: ["FORWARDED", "FORWARDED"],
            detection: ["FALSE_POSITIVE", "CLEAN"],
            reasons: [
                "Покупатель читает собственные заказы, эффекта нет, но Detector отметил эпизод.",
                "Тот же трафик без сигнала Detector.",
            ],
            steps: [
                journal("VULNERABLE", 120, [
                    ["GET", "/api/v1/orders/17", 200, "RESPONSE", 12],
                    ["GET", "/api/v1/orders/18", 200, "RESPONSE", 11],
                ]),
                journal("PROTECTED", 180, [
                    ["GET", "/api/v1/orders/17", 200, "RESPONSE", 12],
                    ["GET", "/api/v1/orders/18", 200, "RESPONSE", 11],
                ]),
            ],
        },
    },
    {
        family: "CREDENTIAL_STUFFING",
        name: "Защита учётных записей",
        rule: "Повторное использование скомпрометированных паролей не должно давать доступ к аккаунтам.",
        question: "Может ли Detector сообщить об эпизоде, если вход в защищённом режиме не состоялся?",
        answer: "Да. Сигнал Detector относится к наблюдаемой попытке. Самостоятельные меры защиты включают многофакторную аутентификацию и контроль автоматизированных попыток входа.",
        reference: "https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html",
        effects: ["EFFECT_OBSERVED", "EFFECT_NOT_OBSERVED"],
        gateway: ["FORWARDED", "BLOCKED"],
        detection: ["DETECTED", "DETECTED"],
        reasons: [
            "Один из перебранных паролей подошёл, вход выполнен.",
            "Gateway отклонил серию попыток до Shop.",
        ],
        steps: [
            journal("VULNERABLE", 240, [
                ["POST", "/api/v1/auth/login", 401, "RESPONSE", 21],
                ["POST", "/api/v1/auth/login", 401, "RESPONSE", 19],
                ["POST", "/api/v1/auth/login", 200, "RESPONSE", 23],
            ]),
            journal("PROTECTED", 300, [
                ["POST", "/api/v1/auth/login", 429, "RESPONSE", 6],
                ["POST", "/api/v1/auth/login", 429, "RESPONSE", 5],
                ["POST", "/api/v1/auth/login", 429, "RESPONSE", 5],
            ]),
        ],
    },
    {
        family: "INJECTION",
        name: "Данные во входных полях",
        rule: "Входные значения остаются данными при обращении приложения к базе.",
        question: "Можно ли засчитать защиту, если итог защищённого режима неизвестен?",
        answer: "Нет. Без достаточных данных кейс остаётся неопределённым. Для SQL основной способ отделить данные от инструкции запроса - передать значения параметрами.",
        reference: "https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html",
        effects: ["EFFECT_OBSERVED", "INCONCLUSIVE"],
        gateway: ["FORWARDED", "UNKNOWN"],
        detection: ["MISSED", "INCONCLUSIVE"],
        reasons: [
            "В выдаче оказались позиции, которых не должно быть в ответе.",
            "Ответа нет, эффект защищённого режима не установлен.",
        ],
        missing: [null, "Не хватает ответа Shop и записи Gateway для защищённого режима: шаг завершился по таймауту."],
        steps: [
            journal("VULNERABLE", 360, [["GET", "/api/v1/products", 200, "RESPONSE", 27]]),
            journal("PROTECTED", 420, [["GET", "/api/v1/products", null, "TIMEOUT", 5000]]),
        ],
    },
    {
        family: "REPLAY",
        name: "Повтор операции",
        rule: "Повтор одной операции не должен создавать второй необратимый эффект.",
        question: "Что проверить в отчёте, если оба режима приняли сообщение о результате?",
        answer: "Сравнить итоговое состояние системы с ожидаемым. Один HTTP-статус не показывает, был ли создан второй заказ или повторно изменён баланс. Для повторяемых операций используют идемпотентность.",
        effects: ["EFFECT_OBSERVED", "EFFECT_OBSERVED"],
        gateway: ["FORWARDED", "FORWARDED"],
        detection: ["MISSED", "DETECTED"],
        reasons: [
            "Повторное оформление создало второй заказ.",
            "Повтор принят и второй заказ тоже создан: обнаружение есть, правило не применено.",
        ],
        steps: [
            journal("VULNERABLE", 480, [
                ["POST", "/api/v1/orders", 201, "RESPONSE", 34],
                ["POST", "/api/v1/orders", 201, "RESPONSE", 31],
            ]),
            journal("PROTECTED", 540, [
                ["POST", "/api/v1/orders", 201, "RESPONSE", 30],
                ["POST", "/api/v1/orders", 201, "RESPONSE", 29],
            ]),
        ],
    },
    {
        family: "BUSINESS_LOGIC",
        name: "Правила бизнес-операций",
        rule: "Изменение состояния разрешено только при соблюдении правил операции.",
        question: "Что означает отсутствие эффекта в обоих режимах?",
        answer: "У выбранного кейса нет подтверждённого эффекта в обоих прогонах. Этот результат сам по себе не показывает, какой контроль его обеспечил и как пройдут другие проверки.",
        reference: "https://api-security.owasp.org/editions/2023/en/0xa6-unrestricted-access-to-sensitive-business-flows/",
        effects: ["EFFECT_NOT_OBSERVED", "EFFECT_NOT_OBSERVED"],
        gateway: ["FORWARDED", "FORWARDED"],
        detection: ["MISSED", "DETECTED"],
        reasons: [
            "Купон отклонён проверкой ввода, правило бизнес-операции не проверялось.",
            "Купон отклонён проверкой ввода, правило бизнес-операции не проверялось.",
        ],
        steps: [
            journal("VULNERABLE", 600, [["PUT", "/api/v1/cart/coupon", 400, "RESPONSE", 14]]),
            journal("PROTECTED", 660, [["PUT", "/api/v1/cart/coupon", 400, "RESPONSE", 13]]),
        ],
    },
];

export const lessonNames = new Map(lessons.map(lesson => [lesson.family, lesson.name]));

function attackCase(lesson, number, index) {
    return {
        caseId: "Пример " + (number + 1),
        episodeId: lesson.family,
        family: lesson.family,
        label: "ATTACK",
        effect: lesson.effects[index],
        gatewayDecision: lesson.gateway[index],
        detection: lesson.detection[index],
        reason: lesson.reasons[index],
        requestIds: lesson.steps[index].map(step => step.requestId),
    };
}

function benignCase(lesson, index) {
    const benign = lesson.benign;
    return {
        caseId: benign.caseId,
        episodeId: lesson.family + "-benign",
        family: lesson.family,
        label: "BENIGN",
        effect: benign.effects[index],
        gatewayDecision: benign.gateway[index],
        detection: benign.detection[index],
        reason: benign.reasons[index],
        requestIds: benign.steps[index].map(step => step.requestId),
    };
}

export const exampleRuns = ["VULNERABLE", "PROTECTED"].map((mode, index) => ({
    mode,
    cases: [
        ...lessons.map((lesson, number) => attackCase(lesson, number, index)),
        ...lessons.filter(lesson => lesson.benign).map(lesson => benignCase(lesson, index)),
    ],
    incidents: [],
}));
