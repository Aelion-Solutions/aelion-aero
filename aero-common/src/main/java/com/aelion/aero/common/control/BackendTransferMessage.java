package com.aelion.aero.common.control;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.GroupTransferResult.PlayerOutcome;
import com.aelion.aero.api.GroupTransferResult.Status;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Messages between a backend and its proxy on {@link #CHANNEL}: a request to move players together,
 * and the result.
 */
public final class BackendTransferMessage {

    public static final String CHANNEL = "aelion:aero";
    public static final int MAX_PLAYERS = 100;
    private static final int VERSION = 1;
    private static final int MAX_TARGET_LENGTH = 128;

    /** Which call the backend wants the proxy to run. */
    public enum Kind {
        GROUP,
        SERVER
    }

    public static final class Request {
        final UUID id;
        final Kind kind;
        final String target;
        final List<UUID> players;

        Request(UUID id, Kind kind, String target, Collection<UUID> players) {
            this.id = id;
            this.kind = kind;
            this.target = target;
            this.players = new ArrayList<UUID>(players);
        }
    }

    public static final class Response {
        final UUID id;
        final GroupTransferResult result;

        Response(UUID id, GroupTransferResult result) {
            this.id = id;
            this.result = result;
        }
    }

    private BackendTransferMessage() {
    }

    static byte[] encode(Request request) {
        return write(out -> {
            writeId(out, request.id);
            out.writeUTF(request.kind.name());
            out.writeUTF(request.target);
            out.writeShort(request.players.size());
            for (UUID player : request.players) {
                writeId(out, player);
            }
        });
    }

    static byte[] encode(Response response) {
        GroupTransferResult result = response.result;
        return write(out -> {
            writeId(out, response.id);
            out.writeUTF(result.status().name());
            out.writeUTF(result.server() == null ? "" : result.server());
            out.writeShort(result.players().size());
            for (Map.Entry<UUID, PlayerOutcome> player : result.players().entrySet()) {
                writeId(out, player.getKey());
                out.writeUTF(player.getValue().name());
            }
        });
    }

    /** @return the request, or {@code null} if the message is not a valid one */
    static Request decodeRequest(byte[] message) {
        return read(message, in -> {
            UUID id = readId(in);
            Kind kind = Kind.valueOf(in.readUTF());
            String target = in.readUTF();
            int count = in.readUnsignedShort();
            if (target.length() > MAX_TARGET_LENGTH || count > MAX_PLAYERS) {
                return null;
            }
            List<UUID> players = new ArrayList<UUID>(count);
            for (int i = 0; i < count; i++) {
                players.add(readId(in));
            }
            return new Request(id, kind, target, players);
        });
    }

    /** @return the response, or {@code null} if the message is not a valid one */
    static Response decodeResponse(byte[] message) {
        return read(message, in -> {
            UUID id = readId(in);
            Status status = Status.valueOf(in.readUTF());
            String server = in.readUTF();
            int count = in.readUnsignedShort();
            Map<UUID, PlayerOutcome> players = new LinkedHashMap<UUID, PlayerOutcome>();
            for (int i = 0; i < count; i++) {
                players.put(readId(in), PlayerOutcome.valueOf(in.readUTF()));
            }
            return new Response(id, new GroupTransferResult(status, server.isEmpty() ? null : server, players));
        });
    }

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private interface Reader<T> {
        T read(DataInputStream in) throws IOException;
    }

    private static byte[] write(Writer writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(VERSION);
            writer.write(out);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot encode transfer message", e);
        }
    }

    private static <T> T read(byte[] message, Reader<T> reader) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(message));
            return in.readUnsignedByte() == VERSION ? reader.read(in) : null;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static void writeId(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static UUID readId(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }
}
