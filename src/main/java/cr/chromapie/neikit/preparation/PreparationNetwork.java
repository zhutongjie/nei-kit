package cr.chromapie.neikit.preparation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.util.ChatComponentTranslation;

import com.gtnewhorizon.gtnhlib.network.base.IPacket;
import com.gtnewhorizon.gtnhlib.network.base.NetworkChannel;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import cr.chromapie.neikit.Backpack;
import cr.chromapie.neikit.Diagnostics;
import io.netty.buffer.Unpooled;

public final class PreparationNetwork {
    static final String NAME = "neikit:prep2";
    private static final int STOCK_BATCH = 16;
    private static final int CLIENT_PAYLOAD_LIMIT = 32766;
    private static final NetworkChannel CHANNEL = new NetworkChannel(NAME);

    private PreparationNetwork() {}

    static void initialize() {
        CHANNEL.toServer(new Subscribe());
        CHANNEL.toServer(new Pull());
        CHANNEL.toServer(new Workbench());
        CHANNEL.toClient(new Stock());
        CHANNEL.toClient(new WorkbenchResult());
        CHANNEL.toServer(new Take());
        CHANNEL.toServer(new SortInventory());
        CHANNEL.toClient(new TakeResult());
        CHANNEL.toServer(new Deposit());
    }

    static boolean send(IPacket packet) {
        // Legacy C17 packets reserve one byte for the SimpleImpl discriminator.
        PacketBuffer buffer = new PacketBuffer(Unpooled.buffer());
        try {
            packet.encode(buffer);
            if (buffer.writerIndex() + 1 > CLIENT_PAYLOAD_LIMIT) return false;
        } catch (IOException e) {
            Diagnostics.failure("Preparation encode " + packet.getClass().getSimpleName(), e);
            return false;
        } finally {
            buffer.release();
        }
        CHANNEL.sendToServer(packet);
        return true;
    }

    static void sendStock(EntityPlayerMP player, int capacity, List<SlotUpdate> changes, boolean reset, long syncId) {
        for (int start = 0; start < changes.size() || start == 0; start += STOCK_BATCH) {
            int end = Math.min(changes.size(), start + STOCK_BATCH);
            CHANNEL.sendTo(new Stock(capacity, reset && start == 0, end == changes.size(),
                    changes.subList(start, end), syncId), player);
        }
    }

    public static final class Subscribe implements IPacket {
        boolean mainOnly;

        public Subscribe() {}

        Subscribe(boolean mainOnly) {
            this.mainOnly = mainOnly;
        }

        @Override
        public void encode(PacketBuffer buf) {
            buf.writeBoolean(mainOnly);
        }

        @Override
        public void decode(PacketBuffer buf) {
            // Older clients sent an empty subscription.
            mainOnly = buf.isReadable() && buf.readBoolean();
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            PreparationStock.of(handler.playerEntity).subscribe(handler.playerEntity, mainOnly);
            Diagnostics.info("Preparation subscribed mainOnly=" + mainOnly);
            return null;
        }
    }

    public static final class Deposit implements IPacket {
        private int window;
        long syncId;
        final int[] counts = new int[Backpack.SIZE - Backpack.HOTBAR];
        final ItemStack[] expected = new ItemStack[counts.length];

        public Deposit() {}

        Deposit(int window, long syncId, ItemStack[] inventory, int[] amounts) {
            this.window = window;
            this.syncId = syncId;
            for (int i = 0; i < counts.length; i++) {
                counts[i] = amounts[i];
                if (counts[i] > 0) expected[i] = inventory[Backpack.HOTBAR + i].copy();
            }
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeByte(window).writeLong(syncId);
            for (int i = 0; i < counts.length; i++) {
                buf.writeInt(counts[i]);
                if (counts[i] > 0) buf.writeItemStackToBuffer(expected[i]);
            }
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            window = buf.readUnsignedByte();
            syncId = buf.readLong();
            for (int i = 0; i < counts.length; i++) {
                counts[i] = buf.readInt();
                expected[i] = counts[i] > 0 ? buf.readItemStackFromBuffer() : null;
            }
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            EntityPlayerMP player = handler.playerEntity;
            Container open = player.openContainer;
            if (open != player.inventoryContainer && !(open instanceof PreparationContainer)) return null;
            if (open.windowId != window || !player.isEntityAlive() || player.inventory.getItemStack() != null
                    || !open.canInteractWith(player) || !open.isPlayerNotUsingContainer(player)) return null;
            PreparationStock stock = PreparationStock.of(player);
            if (!stock.subscribed()) return null;
            stock.sync(player);
            int moved = stock.syncId == syncId ? stock.deposit(player.inventory.mainInventory, counts, expected) : -1;
            Diagnostics.info("Deposit sync=" + syncId + " result=" + (moved > 0 ? "stored count=" + moved
                    : moved == 0 ? "full" : stock.syncId != syncId ? "stock_changed" : "inventory_changed"));
            if (moved > 0) {
                player.inventory.markDirty();
                open.detectAndSendChanges();
                stock.noteStored(moved);
                stock.sync(player);
            } else {
                player.addChatMessage(new ChatComponentTranslation(moved == 0
                        ? "neikit.preparation.deposit_full" : "neikit.preparation.deposit_changed"));
            }
            return null;
        }
    }

    public static final class SortInventory implements IPacket {
        private int window;
        private final int[] order = new int[27];
        private int[] counts;
        private final ItemStack[] expected = new ItemStack[27];

        public SortInventory() {}

        SortInventory(int window, List<Integer> indices, int[] counts, ItemStack[] inventory) {
            this.counts = counts;
            this.window = window;
            for (int i = 0; i < order.length; i++) {
                order[i] = indices.get(i);
                expected[i] = inventory[i + 9];
            }
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeByte(window);
            for (int i = 0; i < order.length; i++) {
                buf.writeByte(order[i]);
                buf.writeItemStackToBuffer(expected[i]);
            }
            if (counts != null) for (int count : counts) buf.writeInt(count);
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            window = buf.readUnsignedByte();
            for (int i = 0; i < order.length; i++) {
                order[i] = buf.readUnsignedByte();
                expected[i] = buf.readItemStackFromBuffer();
            }
            // Older clients only send a permutation.
            if (buf.isReadable()) {
                counts = new int[27];
                for (int i = 0; i < counts.length; i++) counts[i] = buf.readInt();
            }
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            EntityPlayerMP player = handler.playerEntity;
            Container container = player.openContainer;
            if (container.windowId != window || !player.isEntityAlive() || player.inventory.getItemStack() != null
                    || !container.canInteractWith(player) || !container.isPlayerNotUsingContainer(player)) return null;
            if (StockMoves.reorder(player.inventory.mainInventory, order, expected, counts)) {
                Diagnostics.info("Sort accepted split=" + (counts != null));
                player.inventory.markDirty();
                container.detectAndSendChanges();
            } else {
                Diagnostics.info("Sort rejected inventory_or_order_changed");
            }
            return null;
        }
    }

    public static final class Pull implements IPacket {
        private static final int BATCH = 12;
        private static final int ROUND = 255;

        static boolean sendRound(int window, List<ItemStack> requests) {
            return requests.size() <= ROUND && send(new Pull(window, PullPriority.PLAYER_ONLY, requests));
        }
        private int window;
        private PullPriority priority;
        private List<ItemStack> requests;

        public Pull() {}

        private Pull(int window, PullPriority priority, List<ItemStack> requests) {
            this.window = window;
            this.priority = priority;
            this.requests = requests;
        }

        static boolean sendItems(int window, PullPriority priority, List<ItemStack> requests) {
            boolean allSent = true;
            for (int start = 0; start < requests.size(); start += BATCH) {
                allSent &= sendBatch(window, priority, requests.subList(start, Math.min(start + BATCH, requests.size())));
            }
            return allSent;
        }

        private static boolean sendBatch(int window, PullPriority priority, List<ItemStack> requests) {
            if (send(new Pull(window, priority, requests))) return true;
            if (requests.size() == 1) return false;
            int middle = requests.size() / 2;
            boolean first = sendBatch(window, priority, requests.subList(0, middle));
            return sendBatch(window, priority, requests.subList(middle, requests.size())) && first;
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeByte(window).writeByte(priority.ordinal()).writeByte(requests.size());
            for (ItemStack stack : requests) {
                buf.writeItemStackToBuffer(stack);
                buf.writeInt(stack.stackSize);
            }
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            window = buf.readUnsignedByte();
            int mode = buf.readUnsignedByte();
            int count = buf.readUnsignedByte();
            if (mode >= PullPriority.values().length || count > BATCH && mode != PullPriority.PLAYER_ONLY.ordinal()) {
                throw new IOException("Invalid preparation pull");
            }
            priority = PullPriority.values()[mode];
            requests = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                ItemStack stack = buf.readItemStackFromBuffer();
                int amount = buf.readInt();
                if (stack != null && amount > 0) {
                    stack.stackSize = amount;
                    requests.add(stack);
                }
            }
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            EntityPlayerMP player = handler.playerEntity;
            Container container = player.openContainer;
            if (player.isEntityAlive() && container.windowId == window) {
                PreparationSources.pull(player, container, priority, requests);
            }
            return null;
        }
    }

    public static final class Take implements IPacket {
        private int window;
        private int requestId;
        private int source;
        private ItemStack expected;
        private int amount;
        private int mode;
        private int button;

        public Take() {}

        Take(int window, int requestId, int source, ItemStack expected, int amount, int mode, int button) {
            this.window = window;
            this.requestId = requestId;
            this.source = source;
            this.expected = expected;
            this.amount = amount;
            this.mode = mode;
            this.button = button;
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeByte(window).writeInt(requestId).writeShort(source).writeByte(amount).writeByte(mode).writeByte(button);
            buf.writeItemStackToBuffer(expected);
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            window = buf.readUnsignedByte();
            requestId = buf.readInt();
            source = buf.readUnsignedShort();
            amount = buf.readUnsignedByte();
            mode = buf.readUnsignedByte();
            button = buf.readUnsignedByte();
            expected = buf.readItemStackFromBuffer();
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            EntityPlayerMP player = handler.playerEntity;
            Container open = player.openContainer;
            int taken = 0;
            if (open instanceof PreparationContainer && window == open.windowId && source < PreparationStock.SIZE
                    && player.isEntityAlive() && open.canInteractWith(player) && open.isPlayerNotUsingContainer(player)) {
                PreparationContainer container = (PreparationContainer) open;
                taken = container.stock.takeSlice(player, source, expected, amount, mode, button);
            }
            CHANNEL.sendTo(new TakeResult(window, requestId, taken), player);
            Diagnostics.detail("Manual take requested=" + amount + " moved=" + taken + " mode=" + mode);
            if (taken > 0) {
                open.detectAndSendChanges();
                if (mode == 0 || mode == 6) {
                    player.playerNetServerHandler.sendPacket(new S2FPacketSetSlot(-1, -1, player.inventory.getItemStack()));
                }
                ((PreparationContainer) open).stock.sync(player);
            }
            return null;
        }
    }

    public static final class TakeResult implements IPacket {
        private int window;
        private int requestId;
        private int count;

        public TakeResult() {}

        private TakeResult(int window, int requestId, int count) {
            this.window = window;
            this.requestId = requestId;
            this.count = count;
        }

        @Override
        public void encode(PacketBuffer buf) {
            buf.writeByte(window).writeInt(requestId).writeByte(count);
        }

        @Override
        public void decode(PacketBuffer buf) {
            window = buf.readUnsignedByte();
            requestId = buf.readInt();
            count = buf.readUnsignedByte();
        }

        @Override
        @SideOnly(Side.CLIENT)
        public IPacket executeClient(NetHandlerPlayClient handler) {
            PreparationClient.taken(handler, window, requestId, count);
            return null;
        }
    }

    static final class SlotUpdate {
        final int index;
        final ItemStack stack;

        SlotUpdate(int index, ItemStack stack) {
            this.index = index;
            this.stack = stack;
        }
    }

    public static final class Stock implements IPacket {
        int capacity;
        long syncId;
        boolean reset;
        boolean last;
        List<SlotUpdate> slots;

        public Stock() {}

        private Stock(int capacity, boolean reset, boolean last, List<SlotUpdate> slots, long syncId) {
            this.syncId = syncId;
            this.capacity = capacity;
            this.reset = reset;
            this.last = last;
            this.slots = slots;
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeShort(capacity).writeBoolean(reset).writeBoolean(last).writeByte(slots.size());
            for (SlotUpdate slot : slots) {
                buf.writeShort(slot.index);
                buf.writeItemStackToBuffer(slot.stack);
            }
            if (last) buf.writeLong(syncId);
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            capacity = buf.readUnsignedShort();
            reset = buf.readBoolean();
            last = buf.readBoolean();
            int count = buf.readUnsignedByte();
            if (capacity > PreparationStock.SIZE || count > STOCK_BATCH) throw new IOException("Invalid preparation stock");
            slots = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int index = buf.readUnsignedShort();
                if (index >= PreparationStock.SIZE) throw new IOException("Invalid preparation slot");
                slots.add(new SlotUpdate(index, buf.readItemStackFromBuffer()));
            }
            syncId = last && buf.isReadable() ? buf.readLong() : 0;
        }

        @Override
        @SideOnly(Side.CLIENT)
        public IPacket executeClient(NetHandlerPlayClient handler) {
            PreparationClient.receiveStock(handler, this);
            return null;
        }
    }

    public static final class Workbench implements IPacket {
        private int window;
        private int requestId;
        private int crafts;
        private ItemStack[] grid;
        private ItemStack result;

        public Workbench() {}

        Workbench(int window, int requestId, int crafts, ItemStack[] grid, ItemStack result) {
            this.window = window;
            this.requestId = requestId;
            this.crafts = crafts;
            this.grid = grid;
            this.result = result;
        }

        @Override
        public void encode(PacketBuffer buf) throws IOException {
            buf.writeByte(window).writeInt(requestId).writeByte(crafts);
            for (ItemStack stack : grid) buf.writeItemStackToBuffer(stack);
            buf.writeItemStackToBuffer(result);
        }

        @Override
        public void decode(PacketBuffer buf) throws IOException {
            window = buf.readUnsignedByte();
            requestId = buf.readInt();
            crafts = buf.readUnsignedByte();
            if (crafts > 64) throw new IOException("Invalid preparation craft count");
            grid = new ItemStack[9];
            for (int i = 0; i < grid.length; i++) grid[i] = buf.readItemStackFromBuffer();
            result = buf.readItemStackFromBuffer();
        }

        @Override
        public IPacket executeServer(NetHandlerPlayServer handler) {
            EntityPlayerMP player = handler.playerEntity;
            int done = 0;
            if (player.isEntityAlive() && player.openContainer.windowId == window
                    && player.openContainer instanceof PreparationContainer && player.openContainer.canInteractWith(player)
                    && player.openContainer.isPlayerNotUsingContainer(player)) {
                PreparationContainer container = (PreparationContainer) player.openContainer;
                done = container.process(grid, result, crafts, requestId == 0);
                container.detectAndSendChanges();
                container.stock.sync(player);
            }
            if (requestId != 0) CHANNEL.sendTo(new WorkbenchResult(requestId, done), player);
            return null;
        }
    }

    public static final class WorkbenchResult implements IPacket {
        private int requestId;
        private int crafted;

        public WorkbenchResult() {}

        private WorkbenchResult(int requestId, int crafted) {
            this.requestId = requestId;
            this.crafted = crafted;
        }

        @Override
        public void encode(PacketBuffer buf) {
            buf.writeInt(requestId).writeByte(crafted);
        }

        @Override
        public void decode(PacketBuffer buf) {
            requestId = buf.readInt();
            crafted = buf.readUnsignedByte();
        }

        @Override
        @SideOnly(Side.CLIENT)
        public IPacket executeClient(NetHandlerPlayClient handler) {
            PreparationClient.crafted(handler, requestId, crafted);
            return null;
        }
    }
}
