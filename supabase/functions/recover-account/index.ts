import { createClient } from "npm:@supabase/supabase-js@2.90.1";

const headers = { "cache-control": "no-store" };
const reply = (status: number, success = false) => Response.json({ success }, { status, headers });

Deno.serve(async (request) => {
  if (request.method !== "POST") return reply(405);
  const authorization = request.headers.get("Authorization");
  const url = Deno.env.get("SUPABASE_URL");
  const secret = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!authorization || !url || !secret) return reply(503);

  let payload;
  try {
    const reader = request.body?.getReader();
    if (!reader) return reply(400);
    const decoder = new TextDecoder();
    let size = 0;
    let input = "";
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.length;
      if (size > 4096) {
        await reader.cancel();
        return reply(413);
      }
      input += decoder.decode(value, { stream: true });
    }
    payload = JSON.parse(input + decoder.decode());
  } catch {
    return reply(400);
  }

  const username = typeof payload?.username === "string" ? payload.username.trim().toLowerCase() : "";
  const code = typeof payload?.code === "string" ? payload.code.trim().toLowerCase().replaceAll("-", "") : "";
  const password = typeof payload?.password === "string" ? payload.password.trim() : "";
  if (!/^[a-z0-9_.-]{3,32}$/.test(username) || !/^[a-f0-9]{32}$/.test(code)
      || password.length < 6 || new TextEncoder().encode(password).length > 72) return reply(400);

  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(code)));
  const hash = Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
  const admin = createClient(url, secret, { auth: { persistSession: false, autoRefreshToken: false } });
  const result = await admin.rpc("consume_account_recovery_code", {
    alias_email: `bisnor.${username}@bisnor.app`,
    code_hash: hash,
  });
  if (result.error || !result.data) return reply(400);
  // A concurrent request cannot redeem the same code. A failed reset consumes it.
  const updated = await admin.auth.admin.updateUserById(result.data, { password });
  return updated.error ? reply(400) : reply(200, true);
});
