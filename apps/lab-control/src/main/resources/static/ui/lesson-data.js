export const lessonContent = {
    BOLA: {
        task: "Вы вошли как Dave Mustaine. Ваш заказ - номер 1. Какой номер подставить в адрес?",
        missions: [
            ["own", "Откройте свой заказ. Защита не должна мешать хозяину"],
            ["foreign", "Откройте чужой заказ"],
            ["alarm", "Откройте три номера подряд, чтобы Detector поднял тревогу"],
        ],
        code: {
            question: "Перед какой строкой не хватает проверки?",
            lines: [
                "public Order getOrder(Long orderId) {",
                "    var stored = orders.findResponse(orderId)",
                "        .orElseThrow(() -> new NotFoundException());",
                "    return deserialize(stored.responseBody());",
                "}",
            ],
            answer: 3,
            fix: [
                "    if (stored.userId() != currentUserId) {",
                "        throw new NotFoundException();",
                "    }",
            ],
            replace: false,
            why: "Заказ нашёлся, и магазин сразу его отдал. Он знает, кто вошёл, но не сравнил вошедшего с владельцем заказа.",
            wrong: "Эта строка работает правильно. Ищите место, где данные уходят наружу.",
        },
        quiz: {
            question: "Gateway пропустил запрос к чужому заказу. Значит, данные утекли?",
            options: [
                ["Да, раз запрос прошёл", false, "Gateway только передаёт запрос. Чей это заказ, проверяет уже магазин."],
                ["Нет, нужно увидеть чужие данные в ответе", true, "Верно. В магазине с защитой Gateway тоже пропустил запрос, но ответ был 404."],
                ["Да, если Detector поднял тревогу", false, "Тревога говорит о попытке. Она бывает и тогда, когда атака ничего не получила."],
            ],
        },
    },
    CREDENTIAL_STUFFING: {
        task: "У вас список украденных логинов и паролей. В нём 200 пар, подходят только три.",
        missions: [
            ["run", "Проверьте весь список, 200 попыток"],
            ["quiet", "Уложитесь в число попыток, при котором Detector промолчит в обоих магазинах"],
            ["early", "Войдите в чужой аккаунт даже там, где есть защита"],
        ],
        code: {
            question: "Перед какой строкой нужно ограничить попытки?",
            lines: [
                "public LoginResult login(LoginRequest request, String ip) {",
                "    String login = normalize(request.getLogin());",
                "    var user = users.findCredentialsByLogin(login);",
                "    boolean ok = passwords.matches(request.getPassword(), user);",
                "    if (!ok) throw new UnauthorizedException();",
                "    return issueToken(user);",
                "}",
            ],
            answer: 2,
            fix: ["    var permit = limiter.acquire(ip, login);"],
            replace: false,
            why: "Лимит нужен до поиска пользователя и до сравнения пароля. Иначе каждая попытка нагружает сервер и даёт атакующему ещё один шанс.",
            wrong: "Здесь ограничивать рано или уже поздно. Логин нужен, чтобы считать попытки по аккаунту, а пароль проверять ещё нельзя.",
        },
        quiz: {
            question: "Верная пара попалась четвёртой, и вход удался даже с защитой. Лимит сломан?",
            options: [
                ["Да, он обязан был остановить вход", false, "Лимит считает ошибки. До четвёртой попытки их было всего три."],
                ["Нет, лимит останавливает перебор, а не первую верную пару", true, "Верно. Это остаточный риск входа по паролю. Его закрывает второй фактор."],
                ["Да, раз Detector сработал", false, "Detector читает журналы и на вход не влияет."],
            ],
        },
    },
    INJECTION: {
        task: "Поиск по каталогу. В базе есть скрытый товар Draft Canary, которого не должно быть в выдаче.",
        missions: [
            ["plain", "Найдите лампу обычным поиском"],
            ["broken", "Сломайте запрос апострофом. Ошибка 500 - ещё не утечка"],
            ["leak", "Достаньте скрытый товар"],
        ],
        code: {
            question: "Какая строка превращает текст поиска в часть команды?",
            lines: [
                "public List<Product> search(String query) {",
                "    String sql = \"... AND name ILIKE '%%%s%%'\"",
                "        .formatted(query);",
                "    return jdbc.sql(sql)",
                "        .query(Product.class).list();",
                "}",
            ],
            answer: 2,
            fix: [
                "    return jdbc.sql(\"... AND name ILIKE '%' || :query || '%'\")",
                "        .param(\"query\", query)",
            ],
            replace: true,
            caption: "С защитой запрос собран так:",
            why: "formatted вклеивает ввод прямо в команду, поэтому апостроф закрывает строку, а остальное база выполняет. Параметр база всегда читает как данные.",
            wrong: "Эта строка ничего не вклеивает. Ищите место, где query попадает внутрь текста SQL.",
        },
        quiz: {
            question: "На ввод с апострофом магазин ответил 500. Инъекция доказана?",
            options: [
                ["Да, база выполнила чужой код", false, "База как раз не смогла его выполнить. Данные никуда не ушли."],
                ["Нет, доказательство - скрытый товар в выдаче", true, "Верно. 500 подсказывает, что ввод попал в SQL, но эффекта ещё нет."],
                ["Нет, 500 означает, что защита сработала", false, "Защищённый поиск отвечает 200 и ищет апостроф как обычный символ."],
            ],
        },
    },
    REPLAY: {
        task: "Вы оформили заказ, но ответ потерялся. Запрос можно отправить ещё раз.",
        missions: [
            ["first", "Оформите заказ"],
            ["same", "Отправьте тот же запрос ещё раз"],
            ["fresh", "Оформите ту же корзину с новым ключом"],
        ],
        code: {
            question: "Перед какой строкой нужно узнать, не повтор ли это?",
            lines: [
                "public CheckoutResult checkout(String key, CheckoutRequest request) {",
                "    byte[] keyHash = hash(key);",
                "    CartSnapshot cart = loadCart(userId);",
                "    Pricing pricing = calculate(cart);",
                "    Order order = persist(cart, pricing, keyHash);",
                "    return new CheckoutResult(order, false);",
                "}",
            ],
            answer: 2,
            fix: [
                "    lock(userId, keyHash);",
                "    var previous = findByKey(userId, keyHash);",
                "    if (previous.isPresent()) return replay(previous);",
            ],
            replace: false,
            why: "Хеш ключа уже посчитан, но его никто не искал среди прошлых заказов. Проверка должна стоять до чтения корзины, а блокировка - не дать двум повторам пройти одновременно.",
            wrong: "Здесь ещё не с чем сравнивать или уже поздно. Повтор узнают по ключу запроса.",
        },
        quiz: {
            question: "Оба магазина на повтор ответили 201. Они сработали одинаково?",
            options: [
                ["Да, статус один и тот же", false, "Статус одинаковый, а заказов в базе разное число."],
                ["Нет, нужно посчитать заказы", true, "Верно. С защитой это прежний заказ и заголовок Idempotency-Replayed. Без защиты создан второй."],
                ["Нет, защита обязана ответить ошибкой", false, "Повтор после потери ответа - нормальная ситуация. Клиенту нужен прежний результат, а не ошибка."],
            ],
        },
    },
    BUSINESS_LOGIC: {
        task: "Соберите заказ. Количество, купон и итоговую сумму присылает клиент, то есть вы.",
        missions: [
            ["fair", "Оформите честный заказ"],
            ["coupon", "Примените негодный купон"],
            ["price", "Заплатите 1 рубль"],
            ["quantity", "Закажите 0 или -1 штуку"],
        ],
        code: {
            question: "Какая строка верит сумме от клиента?",
            lines: [
                "Pricing calculate(CartSnapshot cart, long quotedTotal) {",
                "    long subtotal = sum(cart.items());",
                "    long discount = subtotal * coupon.percent() / 100;",
                "    coupons.tryConsume(coupon.id());",
                "    return new Pricing(subtotal, discount, quotedTotal);",
                "}",
            ],
            answer: 4,
            fix: [
                "    long total = subtotal - discount;",
                "    if (total != quotedTotal) throw new ConflictException();",
                "    return new Pricing(subtotal, discount, total);",
            ],
            replace: true,
            why: "Сервер всё посчитал сам, но в заказ записал число клиента. Сумму от клиента можно только сверить со своей.",
            wrong: "Сумма от клиента приходит в quotedTotal. Найдите, где она становится ценой заказа.",
        },
        quiz: {
            question: "Каждый запрос был правильным по формату. Почему заказ всё равно нечестный?",
            options: [
                ["Нужно строже проверять формат JSON", false, "JSON был корректным. Число 1 - нормальная сумма, просто не для этой корзины."],
                ["Нарушено правило магазина, а не формат", true, "Верно. Такие ошибки видны, только если сервер сам знает цену, срок купона и лимиты."],
                ["Gateway должен был это заметить", false, "Gateway не знает цен и купонов. Правила магазина проверяет магазин."],
            ],
        },
    },
};
export const lessonParts = family => [...lessonContent[family].missions.map(([id]) => id), "code", "quiz"];
