import { McpServer } from "@modelcontextprotocol/server";
import { z } from "zod/v4";
import { generate, planSchema, sessionCoordinate } from "./recipe.js";
import { operation, retryRequest, useSession, listSessions } from "./construction.js";
import { exportBuild } from "./export.js";
import { previewFor, refreshPreview, stopPreview, type View } from "./preview.js";
import { renderWorld } from "./preview-render.js";

const wrap = async (fn: () => Promise<unknown>) => {
    try {
        const result = await fn();
        return {
            structuredContent: result as Record<string, unknown>,
            content: [{ type: "text" as const, text: JSON.stringify(result) }],
        };
    } catch (error) {
        return {
            isError: true,
            content: [
                {
                    type: "text" as const,
                    text:
                        error instanceof Error
                            ? error.message
                            : "Operation failed",
                },
            ],
        };
    }
};
export function registerConstruction(mcp: McpServer) {
    const previewRef = z.object({ work_ref: z.uuid() });
    const coordinate = z.number().min(-120_000_000).max(120_000_000);
    const position = z.tuple([coordinate, coordinate, coordinate]);
    const coverage = (view: View) => ({ ready_sections: view.sections.size - view.refreshing.size,
        total_sections: view.total, sequence: view.sequence, compressed_bytes: view.received });
    const previewStatus = async (work_ref: string) => {
        const { socket, view } = await previewFor(work_ref);
        if (socket.readyState !== socket.OPEN) throw Error("Preview disconnected; retry to resubscribe");
        return { view, status: coverage(view) };
    };
    mcp.registerTool("preview_status", {
        description: "Check live preview coverage for a construction session. Opens or reconnects the background subscription as needed.",
        inputSchema: previewRef,
    }, ({ work_ref }) => wrap(async () => (await previewStatus(work_ref)).status));
    mcp.registerTool("preview_stop", {
        description: "Close the live preview subscription and release its local memory.", inputSchema: previewRef,
    }, ({ work_ref }) => wrap(async () => { await stopPreview(work_ref); return { stopped: true }; }));
    mcp.registerTool("preview_refresh", {
        description: "Discard cached world data and start a fresh preview subscription for this session. Use after WorldEdit or other changes that did not reach the cache. Poll preview_status for coverage. Only loaded chunks are captured.",
        inputSchema: previewRef,
    }, ({ work_ref }) => wrap(async () => {
        const { view } = await refreshPreview(work_ref);
        return { ...coverage(view), refreshing: view.sections.size < view.total };
    }));
    mcp.registerTool("render_world", {
        description: "Render the in-memory snapshot as a textured PNG using Lodestone. Coordinates are relative to the session origin. Optional simulated blocks show local AI construction, rollback, or restore predictions and do not change the world. Missing sections are not verified air.",
        inputSchema: previewRef.extend({
            camera: z.object({ position, target: position, fov: z.number().min(15).max(100).default(45) }).optional(),
            simulated_plan: planSchema.optional(),
        }),
    }, async ({ work_ref, camera, simulated_plan }) => {
        try {
            const { view, status } = await previewStatus(work_ref);
            if (!view.sections.size) throw Error("Preview is still warming up; poll preview_status");
            const rendered = await renderWorld(view, camera, simulated_plan?.blocks);
            const metadata = { ...status, camera: rendered.camera, simulated_blocks: simulated_plan?.blocks.length ?? 0 };
            return { structuredContent: metadata, content: [
                { type: "text" as const, text: JSON.stringify(metadata) },
                { type: "image" as const, mimeType: "image/png", data: rendered.image.toString("base64") },
            ] };
        } catch (error) { return wrap(async () => { throw error; }); }
    });
    mcp.registerTool(
        "use_session",
        {
            description:
                "Bind an explicit server and session UUID and return a persistent work_ref, approved regions, plans and tasks. Set mode=resume to recover an active session; this never starts or repeats work.",
            inputSchema: z.object({ server: z.url().max(512), uuid: z.uuid(), mode: z.enum(["bind", "resume"]).optional() }),
        },
        ({ server, uuid, mode }) => wrap(() => useSession(server, uuid, mode === "resume")),
    );
    mcp.registerTool("set_requirement", {
        description: "Persist the player's explicitly supplied original building request, or an explicit change, for recovery. Never infer missing chat text.",
        inputSchema: z.object({ work_ref: z.uuid(), requirement: z.string().max(16000) }),
    }, ({ work_ref, requirement }) => wrap(() => operation(work_ref, { action: "set_requirement", requirement })));
    mcp.registerTool("expand", {
        description: "Expand an active construction session from its outermost face in a world-axis direction. Requires the player to enable /ebai ai-expand in game first. Check ai_expansion_enabled in status. Range limits, region conflicts and server approvals apply, and no construction or restoration tasks may be pending. Returns updated approved regions with the same fixed origin. After a lost response use retry_request with the original request_id.",
        inputSchema: z.object({
            work_ref: z.uuid(),
            direction: z.enum(["east", "west", "up", "down", "south", "north"]),
            blocks: z.int().min(1).max(60_000_000),
        }),
    }, ({ work_ref, direction, blocks }) => wrap(() => operation(work_ref, { action: "expand", direction, blocks })));
    mcp.registerTool("list_sessions", {
        description: "List accessible active sessions on an explicit server. Ask the player to choose when multiple candidates exist; never select the most recent.",
        inputSchema: z.object({ server: z.url().max(512) }),
    }, ({ server }) => wrap(() => listSessions(server)));
    const readBounds = z.object({
        work_ref: z.uuid(),
        min_x: sessionCoordinate, min_y: sessionCoordinate, min_z: sessionCoordinate,
        max_x: sessionCoordinate, max_y: sessionCoordinate, max_z: sessionCoordinate,
        step: z.int().positive(),
    });
    mcp.registerTool("read_heightmap", {
        description: "First choice for terrain, slopes, foundations and approaches. Read the highest non-air block in each sampled column of an inclusive relative box. Null y means an empty column. Use step 1 for exact column positions. Use read_blocks only when more vertical detail or existing structure states are needed.",
        inputSchema: readBounds,
    }, ({ work_ref, ...bounds }) => wrap(() => operation(work_ref, { action: "read_heightmap", ...bounds })));
    mcp.registerTool("read_blocks", {
        description: "Read exact states in an inclusive relative box. For an existing structure or several layers, explicitly use format=columns to cover a larger box in one call. Columns contain x, z and runs of [count, state], starting at min_y and advancing by step per block. Omit format for individual samples. Tighten Y bounds to the layers you need. Never repeat a rejected size unchanged. On a rate error, wait for the reported time before retrying.",
        inputSchema: readBounds.extend({ format: z.enum(["samples", "columns"]).optional() }),
    }, ({ work_ref, ...bounds }) => wrap(() => operation(work_ref, { action: "read_blocks", ...bounds })));
    mcp.registerTool(
        "plan",
        {
            description:
                "Submit a complete version-1 block plan using fixed-origin relative coordinates, which may be negative. Call status for the current relative_regions; every block must belong to at least one approved region. Supported block entities can carry optional nbt as a SNBT compound string; this needs server permission. Explicit air clears blocks; omitted coordinates stay untouched. Returns plan_id, no world writes.",
            inputSchema: z.object({ work_ref: z.uuid(), plan: planSchema }),
        },
        ({ work_ref, plan }) =>
            wrap(() => operation(work_ref, { action: "plan", plan })),
    );
    mcp.registerTool(
        "plan_recipe",
        {
            description:
                "Default building workflow: run a JavaScript recipe in an OS sandbox using the Minecraft Builder/Lodestone api. Recipe coordinates stay local and nonnegative. Set offset to place recipe-local (0,0,0) at any signed coordinate in the approved relative_regions returned by session. For block entity data use api.createBlockNbt and pass it as the fifth argument to api.setBlock. Only block data is submitted; no NBT file. Then execute the returned plan_id.",
            inputSchema: z.object({
                work_ref: z.uuid(),
                recipe: z.string().min(1).max(262144),
                offset: z.tuple([sessionCoordinate, sessionCoordinate, sessionCoordinate]).optional(),
            }),
        },
        ({ work_ref, recipe, offset = [0, 0, 0] }) =>
            wrap(async () => {
                const generated = await generate(recipe);
                const plan = planSchema.parse({ version: 1, blocks: generated.blocks.map(({ x, y, z, ...block }) => ({
                    ...block, x: x + offset[0], y: y + offset[1], z: z + offset[2],
                })) });
                return operation(work_ref, { action: "plan", plan });
            }),
    );
    for (const action of [
        "status",
        "history",
        "commit",
    ] as const) {
        mcp.registerTool(
            action,
            {
                description:
                    action === "commit"
                        ? "Save checkpoint when no construction or restoration tasks are pending; returns commit_id."
                        : action === "status"
                            ? "Read current approved relative_regions, ai_expansion_enabled and durable task progress and conflicts for work_ref. Check before planning or after expansion. The world_origin is fixed; relative_bounds is only the outer box and gaps are not approved."
                            : "Read saved checkpoints for work_ref.",
                inputSchema: z.object({
                    work_ref: z.uuid(),
                    message: z.string().max(256).optional(),
                }),
            },
            ({ work_ref, message }) =>
                wrap(() =>
                    operation(work_ref, {
                        action,
                        ...(action === "commit"
                            ? { message: message ?? "" }
                            : {}),
                    }),
                ),
        );
    }
    mcp.registerTool(
        "execute",
        {
            description:
                "Queue the accepted plan. A plan can only be queued once. Current permissions and all region approvals are checked before writes.",
            inputSchema: z.object({ work_ref: z.uuid(), plan_id: z.uuid() }),
        },
        ({ work_ref, plan_id }) =>
            wrap(() => operation(work_ref, { action: "execute", plan_id })),
    );
    mcp.registerTool(
        "restore",
        {
            description:
                "Restore a checkpoint in batches, preserving later human changes and reporting conflicts. Ownership bypass still requires permission and region approval.",
            inputSchema: z.object({ work_ref: z.uuid(), commit_id: z.uuid() }),
        },
        ({ work_ref, commit_id }) =>
            wrap(() => operation(work_ref, { action: "restore", commit_id })),
    );
    mcp.registerTool(
        "rollback",
        {
            description:
                "Roll back one task including an interrupted or unconfirmed batch; preserve later human changes.",
            inputSchema: z.object({ work_ref: z.uuid(), task_id: z.uuid() }),
        },
        ({ work_ref, task_id }) =>
            wrap(() => operation(work_ref, { action: "rollback", task_id })),
    );
    mcp.registerTool(
        "retry_request",
        {
            description:
                "Retry a persisted request after timeout/disconnect, retaining original server/session/request/payload. Never starts a replacement task.",
            inputSchema: z.object({ work_ref: z.uuid(), request_id: z.uuid() }),
        },
        ({ work_ref, request_id }) =>
            wrap(() => retryRequest(work_ref, request_id)),
    );
    mcp.registerTool(
        "export",
        {
            description:
                "Only when user explicitly asks for a file: export a recipe to local vanilla NBT or Sponge .schem. No session required, no world writes.",
            inputSchema: z.object({
                recipe: z.string().min(1).max(262144),
                format: z.enum(["nbt", "schem"]),
                name: z.string().regex(/^[a-zA-Z0-9_-]{1,64}$/),
            }),
        },
        ({ recipe, format, name }) =>
            wrap(async () => exportBuild(await generate(recipe), format, name)),
    );
}
