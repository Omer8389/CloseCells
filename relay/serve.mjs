import {createServer} from "node:http";
import {Readable} from "node:stream";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {fileURLToPath} from "node:url";
import worker from "./worker.mjs";

export function createDatabase(path = ":memory:") {
  const sql = new DatabaseSync(path);
  sql.exec("PRAGMA journal_mode = WAL");
  sql.exec(readFileSync(new URL("schema.sql", import.meta.url), "utf8"));
  function prepare(query) {
    const statement = sql.prepare(query);
    return {
      bind(...args) {
        return {
          run() { return {meta:statement.run(...args)}; },
          first() { return statement.get(...args) ?? null; },
          all() { return {results:statement.all(...args)}; }
        };
      }
    };
  }
  return {
    prepare,
    batch(queries) {
      sql.exec("BEGIN");
      try {
        const results = queries.map(query => query.run());
        sql.exec("COMMIT");
        return results;
      } catch (error) {
        sql.exec("ROLLBACK");
        throw error;
      }
    },
    close() { sql.close(); }
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const token = process.env.RELAY_ACCESS_KEY ?? "";
  if (!/^[A-Za-z0-9_-]{24,128}$/.test(token)) {
    throw new Error("Set RELAY_ACCESS_KEY to a random access key of at least 24 characters.");
  }
  const env = {
    RELAY_ACCESS_KEY:token,
    PHONE_DIRECTORY_KEY:process.env.PHONE_DIRECTORY_KEY,
    TELEGRAM_GATEWAY_TOKEN:process.env.TELEGRAM_GATEWAY_TOKEN,
    DB:createDatabase(process.env.RELAY_DB ?? "./closecells-relay.sqlite")
  };
  const port = Number(process.env.RELAY_PORT ?? 8787);
  createServer(async (incoming, outgoing) => {
    try {
      const method = incoming.method ?? "GET";
      const request = new Request(new URL(incoming.url ?? "/", "http://127.0.0.1"), {
        method, headers:incoming.headers,
        ...((method === "GET" || method === "HEAD") ? {} : {body:Readable.toWeb(incoming),duplex:"half"})
      });
      const response = await worker.fetch(request, env);
      outgoing.writeHead(response.status, Object.fromEntries(response.headers));
      outgoing.end(Buffer.from(await response.arrayBuffer()));
    } catch {
      outgoing.writeHead(400, {"Content-Type":"text/plain"});
      outgoing.end("Invalid request");
    }
  }).listen(port, "127.0.0.1");
  process.stdout.write("CloseCells relay listening on 127.0.0.1:" + port + "\n");
}
