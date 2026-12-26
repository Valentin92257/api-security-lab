import {parseArgs} from "node:util";
import {createMock, token} from "./control.mjs";

const usage = "Запуск: ./scripts/ui-mock.sh [--port 8931] [--empty]\n  --port   порт на 127.0.0.1\n  --empty  начать без готовых прогонов";

function readOptions() {
    try {
        const {values} = parseArgs({options: {port: {type: "string", default: "8931"}, empty: {type: "boolean"}, help: {type: "boolean"}}});
        const port = Number(values.port);
        if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error("Порт должен быть числом от 1 до 65535");
        return {...values, port};
    } catch (error) {
        console.error(error.message + "\n\n" + usage);
        process.exit(1);
    }
}

const {port, empty, help} = readOptions();
if (help) {
    console.log(usage);
    process.exit(0);
}

const address = "http://127.0.0.1:" + port + "/";
createMock({empty}).on("error", error => {
    console.error(error.code === "EADDRINUSE"
        ? "Порт " + port + " занят. Возможно, мок уже запущен: " + address + "\nДругой порт: ./scripts/ui-mock.sh --port " + (port + 1)
        : error.message);
    process.exit(1);
}).listen(port, "127.0.0.1", () => {
    console.log("Интерфейс с учебными данными: " + address + "\nТокен для входа: " + token + "\nОстановить: Ctrl+C");
});
