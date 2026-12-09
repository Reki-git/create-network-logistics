package dev.createnetworklogistics;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllDataComponents;
import com.simibubi.create.AllItems;
import com.mojang.authlib.GameProfile;
import com.simibubi.create.content.fluids.tank.CreativeFluidTankBlockEntity.CreativeSmartFluidTank;
import com.simibubi.create.content.fluids.tank.FluidTankBlockEntity;
import com.simibubi.create.content.kinetics.motor.CreativeMotorBlockEntity;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.crate.CreativeCrateBlockEntity;
import com.simibubi.create.content.logistics.factoryBoard.FactoryPanelBlock.PanelSlot;
import com.simibubi.create.content.logistics.factoryBoard.FactoryPanelBlockEntity;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;
import com.simibubi.create.content.logistics.packagerLink.PackagerLinkBlockEntity;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.packager.PackagerBlock;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.stockTicker.StockTickerBlockEntity;
import com.simibubi.create.content.logistics.vault.ItemVaultBlock;
import com.simibubi.create.content.logistics.vault.ItemVaultBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.inventory.TankManipulationBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(CreateNetworkLogistics.MOD_ID)
@PrefixGameTestTemplate(false)
public final class NetworkGameTests {
    @GameTest(template = "test_area")
    public static void accessInterfaceStaysFullWithHalfBlockBus(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        var base = NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE).defaultBlockState();
        var level = test.getLevel();
        var absolute = test.absolutePos(pos);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS).defaultBlockState();
        var shape = bus.getShape(level, absolute);
        for (Direction.Axis axis : Direction.Axis.values()) {
            test.assertTrue(shape.min(axis) == 0.25 && shape.max(axis) == 0.75,
                    "An isolated bus must occupy the central half of each axis");
        }
        for (Direction side : Direction.values()) {
            var state = base.setValue(BlockStateProperties.FACING, side.getOpposite());
            test.setBlock(pos, state);
            test.setBlock(pos.relative(side), bus);
            var connected = test.getBlockState(pos);
            test.assertTrue(connected.getValue(StorageConnections.property(side)), "Missing bus connection");
            for (var variant : List.of(state, connected)) {
                test.assertTrue(net.minecraft.world.level.block.Block.isShapeFullBlock(variant.getShape(level, absolute))
                        && net.minecraft.world.level.block.Block.isShapeFullBlock(variant.getCollisionShape(level, absolute)),
                        "The interface must always have a full outline and collision shape");
            }
            test.setBlock(pos.relative(side), Blocks.AIR);
            test.assertTrue(test.getBlockState(pos).equals(state), "Removing the bus should clear the connection");
        }
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageReadsAndFiltersRealContainers(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(2, 2, 3);
        PoweredNode server = storage(test, serverPos, DeviceType.ANDESITE_SERVER, 21);
        PoweredNode fluidOnly = storage(test, new BlockPos(2, 2, 7), DeviceType.COPPER_SERVER, 21);
        test.succeedWhen(() -> {
            test.assertTrue(server.online() && fluidOnly.online(), "Servers should receive power from their bottom shaft");
            test.assertTrue(!server.getBlockState().getValue(BlockStateProperties.EAST),
                    "A storage access interface alone should leave the server casing plain");
            var world = NetworkWorld.get(test.getLevel());
            test.assertTrue(world.storage.stock(server).stream().mapToLong(StorageNetwork.Stock::count).sum() == 21,
                    "The attached chest should contribute its actual inventory");
            test.assertTrue(world.storage.stock(fluidOnly).isEmpty(), "A copper server must ignore an item inventory");
            test.assertTrue(world.storage.extract(server, new ItemStack(Items.IRON_INGOT), 8, true).getCount() == 8,
                    "The server should be able to simulate extraction");
            test.assertTrue(world.storage.stock(server).getFirst().count() == 21, "Simulation must leave inventory unchanged");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void fluidStockDistinguishesFiniteAndUnlimitedSources(GameTestHelper test) {
        BlockPos pos = new BlockPos(5, 2, 4);
        PoweredNode server = powered(test, pos, DeviceType.BEACON_SERVER);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        test.setBlock(pos.east(), bus);
        test.setBlock(pos.east(2), AllBlocks.FLUID_TANK.get());
        test.setBlock(pos.east().south(), AllBlocks.CREATIVE_FLUID_TANK.get());
        test.setBlock(pos.east().north(), AllBlocks.HOSE_PULLEY.getDefaultState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST));
        FluidTankBlockEntity finite = test.getBlockEntity(pos.east(2));
        FluidTankBlockEntity creative = test.getBlockEntity(pos.east().south());
        finite.getTankInventory().fill(new FluidStack(Fluids.WATER, 1700), FluidAction.EXECUTE);
        ((CreativeSmartFluidTank) creative.getTankInventory()).setContainedFluid(new FluidStack(Fluids.LAVA, 1000));
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(server.online(), "The fluid server should reach its operating speed");
            test.assertTrue(test.getBlockState(pos.east()).getValue(BlockStateProperties.NORTH),
                    "The storage bus should connect to the hose pulley's fluid port");
            var fluids = storage.fluids(server);
            test.assertTrue(fluids.stream().anyMatch(stock -> stock.stack().getFluid() == Fluids.WATER
                    && stock.count() == 1700 && !stock.infinite()), "The regular tank should report exactly 1700 mB");
            test.assertTrue(fluids.stream().anyMatch(stock -> stock.stack().getFluid() == Fluids.LAVA
                    && stock.count() == Long.MAX_VALUE && stock.infinite()), "The creative tank should report infinite lava");
        }).thenExecute(() -> {
            server.settings().infiniteFluidLimit = 2500;
            var requested = new FluidStack(Fluids.LAVA, 6000);
            test.assertTrue(storage.drain(server, requested, FluidAction.SIMULATE).getAmount() == 2500
                    && storage.drain(server, requested, FluidAction.EXECUTE).getAmount() == 2500
                    && storage.drain(server, requested, FluidAction.EXECUTE).getAmount() == 2500,
                    "The creative tank should replenish across drains and respect a per-request limit");
            test.assertTrue(finite.getTankInventory().getFluidAmount() == 1700, "Drawing lava should leave water untouched");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void organizingStorageLocksCachedAutomationAndConservesStock(GameTestHelper test) {
        BlockPos pos = new BlockPos(5, 2, 4);
        PoweredNode server = powered(test, pos, DeviceType.BEACON_SERVER);
        test.setBlock(pos.east(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.east().north(), Blocks.CHEST);
        test.setBlock(pos.east(2), AllBlocks.FLUID_TANK.get());
        test.setBlock(pos.east().south(), AllBlocks.FLUID_TANK.get());
        ChestBlockEntity chest = test.getBlockEntity(pos.east().north());
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 12));
        chest.setItem(1, new ItemStack(Items.IRON_INGOT, 18));
        FluidTankBlockEntity first = test.getBlockEntity(pos.east(2));
        FluidTankBlockEntity second = test.getBlockEntity(pos.east().south());
        var world = NetworkWorld.get(test.getLevel());
        test.startSequence().thenWaitUntil(() -> test.assertTrue(server.online(), "Server must be online"))
                .thenExecute(() -> {
                    first.getTankInventory().setCapacity(16_000);
                    first.getTankInventory().fill(new FluidStack(Fluids.WATER, 1800), FluidAction.EXECUTE);
                    second.getTankInventory().fill(new FluidStack(Fluids.WATER, 1200), FluidAction.EXECUTE);
                    var automation = new StorageItemAccess(() -> server);
                    test.assertTrue(automation.getSlots() == 27, "Warm the automation cache before the organizer runs");
                    var blocked = new ArrayList<Boolean>();
                    try {
                        var callback = SmartFluidTank.class.getDeclaredField("updateCallback");
                        callback.setAccessible(true);
                        var tank = first.getTankInventory();
                        @SuppressWarnings("unchecked")
                        Consumer<FluidStack> update = (Consumer<FluidStack>) callback.get(tank);
                        callback.set(tank, (Consumer<FluidStack>) stack -> {
                            blocked.add(automation.extractItem(0, 1, false).isEmpty()
                                    && world.storage.fill(server, new FluidStack(Fluids.WATER, 1), FluidAction.EXECUTE) == 0);
                            update.accept(stack);
                        });
                        try {
                            UUID player = UUID.randomUUID();
                            test.assertTrue(world.storage.organize(server, player) == StorageOrganizer.Result.ORGANIZED,
                                    "Finite item and fluid storage should organize successfully");
                            int callbacks = blocked.size();
                            test.assertTrue(world.storage.organize(server, player) == StorageOrganizer.Result.UNCHANGED
                                            && blocked.size() == callbacks,
                                    "An already organized tank must not be drained or refilled");
                        } finally {
                            callback.set(tank, update);
                        }
                    } catch (ReflectiveOperationException exception) {
                        throw new IllegalStateException("Could not instrument the Create tank test fixture", exception);
                    }
                    test.assertTrue(blocked.size() >= 2 && blocked.stream().allMatch(Boolean::booleanValue),
                            "Both extraction and refill callbacks must see closed access even with a cached handler");
                    test.assertTrue(first.getTankInventory().getFluidAmount() == 3000 && second.getTankInventory().isEmpty(),
                            "Water must be conserved and grouped in the larger tank");
                    test.assertTrue(chest.getItem(0).getCount() == 30 && chest.getItem(1).isEmpty(),
                            "Items must be conserved and grouped");
                    test.assertTrue(automation.extractItem(0, 1, true).getCount() == 1,
                            "Access must resume as soon as the organizer releases the bus");
                }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void organizationRecoversStockWhenHandlersRejectOrVoid(GameTestHelper test) {
        var source = new FluidTank(8000) {
            @Override public int fill(FluidStack stack, FluidAction action) {
                return 0;
            }
        };
        source.setFluid(new FluidStack(Fluids.WATER, 1000));
        var voiding = new FluidTank(16_000) {
            @Override public int fill(FluidStack stack, FluidAction action) {
                return stack.getAmount();
            }
        };
        var itemRecovery = new ArrayList<ItemStack>();
        var fluidRecovery = new ArrayList<FluidStack>();
        var result = StorageOrganizer.organize(List.of(), List.of(
                new StorageNetwork.FluidSource(source, false, null, null, null),
                new StorageNetwork.FluidSource(voiding, false, null, null, null)), itemRecovery::add, fluidRecovery::add);
        test.assertTrue(result == StorageOrganizer.Result.RECOVERED && itemRecovery.isEmpty()
                        && fluidRecovery.size() == 1 && fluidRecovery.getFirst().getAmount() == 1000
                        && source.isEmpty() && voiding.isEmpty(),
                "Simulated and reported acceptance cannot consume the actual buffered quantity");
        var world = new NetworkWorld();
        UUID player = UUID.randomUUID();
        world.transfers.recover(player, new ItemStack(Items.IRON_INGOT, 256));
        world.transfers.recoverFluid(player, fluidRecovery.getFirst());
        var saved = new net.minecraft.nbt.CompoundTag();
        world.transfers.save(saved, test.getLevel().registryAccess());
        var reloaded = new NetworkWorld();
        reloaded.transfers.load(saved, test.getLevel().registryAccess());
        var roundTrip = new net.minecraft.nbt.CompoundTag();
        reloaded.transfers.save(roundTrip, test.getLevel().registryAccess());
        test.assertTrue(saved.equals(roundTrip) && saved.getList("Recovery", net.minecraft.nbt.Tag.TAG_COMPOUND).size() == 2,
                "Fluid and bulk item recovery must survive saving and loading");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void organizingRecoversAfterExtractionHandlerThrows(GameTestHelper test) {
        var source = new ItemStackHandler(1) {
            @Override
            public ItemStack extractItem(int slot, int amount, boolean simulate) {
                ItemStack result = super.extractItem(slot, amount, simulate);
                if (!simulate) {
                    throw new NoSuchMethodError("Test handler failed after removing the stack");
                }
                return result;
            }
        };
        source.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, 21));
        var destination = new ItemStackHandler(1) {
            @Override public int getSlotLimit(int slot) { return 128; }
        };
        var recovered = new ArrayList<ItemStack>();
        var organizers = List.of(new StorageNetwork.Items(source, stack -> true, false, null),
                new StorageNetwork.Items(destination, stack -> true, false, null));
        var result = StorageOrganizer.organize(organizers, List.of(), recovered::add, unused -> {});
        test.assertTrue(result == StorageOrganizer.Result.NO_LAYOUT && source.getStackInSlot(0).getCount() == 21
                        && destination.getStackInSlot(0).isEmpty() && recovered.isEmpty(),
                "An exception after a real extraction must still restore the observed removed items");
        test.succeed();
    }

    @GameTest(template = "test_area")
    public static void organizingChecksTotalsAfterAllRefills(GameTestHelper test) {
        FluidTank waterTarget = new FluidTank(16_000);
        var lavaTarget = new FluidTank(8000) {
            @Override
            public int fill(FluidStack stack, FluidAction action) {
                int inserted = super.fill(stack, action);
                if (action.execute()) {
                    waterTarget.drain(500, FluidAction.EXECUTE);
                }
                return inserted;
            }
        };
        var water = new FluidTank(1000);
        water.setFluid(new FluidStack(Fluids.WATER, 1000));
        var lava = new FluidTank(1000);
        lava.setFluid(new FluidStack(Fluids.LAVA, 750));
        var sources = java.util.stream.Stream.of(waterTarget, lavaTarget, water, lava)
                .map(tank -> new StorageNetwork.FluidSource(tank, false, null, null, null)).toList();
        var result = StorageOrganizer.organize(List.of(), sources, unused -> {}, unused -> {});
        test.assertTrue(result == StorageOrganizer.Result.UNVERIFIED && waterTarget.getFluidAmount() == 500,
                "A later write that changes an already-verified tank must prevent a success notice");
        test.succeed();
    }

    @GameTest(template = "test_area")
    public static void fullCreativeInventoryKeepsReturnedItems(GameTestHelper test) {
        var level = test.getLevel();
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "recovery-test"),
                ClientInformation.createDefault());
        player.getAbilities().instabuild = true;
        var inventory = player.getInventory();
        for (int index = 0; index < inventory.items.size(); index++) {
            inventory.setItem(index, new ItemStack(Items.COBBLESTONE, 64));
        }
        var transfers = new NetworkWorld().transfers;
        transfers.recover(player.getUUID(), new ItemStack(Items.IRON_INGOT, 100));
        transfers.claim(player);
        inventory.setItem(0, ItemStack.EMPTY);
        transfers.claim(player);
        var tag = new net.minecraft.nbt.CompoundTag();
        transfers.save(tag, level.registryAccess());
        var remaining = tag.getList("Recovery", net.minecraft.nbt.Tag.TAG_COMPOUND);
        test.assertTrue(player.hasInfiniteMaterials() && inventory.getItem(0).is(Items.IRON_INGOT)
                        && inventory.getItem(0).getCount() == 64 && remaining.size() == 1
                        && ItemStack.parseOptional(level.registryAccess(), remaining.getCompound(0).getCompound("Item")).getCount() == 36,
                "A full creative inventory must leave unplaced returns in saved recovery");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageDriveConsolidatesAndFreezesItems(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        var server = powered(test, pos, DeviceType.BEACON_SERVER);
        test.setBlock(pos.east(), NetworkContent.STORAGE_DRIVE.get());
        test.setBlock(pos.west(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.west(2), Blocks.CHEST);
        StorageDrive drive = test.getBlockEntity(pos.east());
        ChestBlockEntity chest = test.getBlockEntity(pos.west(2));
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        chest.setItem(0, iron.copyWithCount(37));
        chest.setItem(1, new ItemStack(Items.GOLD_INGOT, 5));
        drive.bind(iron, FluidStack.EMPTY);
        var level = test.getLevel();
        var storage = NetworkWorld.get(level).storage;
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(drive.getBlockState().getValue(StorageDriveBlock.CONNECTED)
                            && drive.items().getStackInSlot(0).getCount() == 37 && chest.getItem(0).isEmpty(),
                    "The drive must collect its bound stock from the same server");
        }).thenExecute(() -> {
            drive.bind(new ItemStack(Items.GOLD_INGOT), FluidStack.EMPTY);
            test.assertTrue(iron.getCount() == 1 && chest.getItem(1).getCount() == 5 && drive.item().is(Items.IRON_INGOT),
                    "Binding takes no sample and cannot change once the drive contains stock");
            test.assertTrue(storage.insert(server, iron.copyWithCount(5), false).isEmpty()
                            && drive.items().getStackInSlot(0).getCount() == 42 && chest.getItem(0).isEmpty(),
                    "Server deposits of the bound item must prioritize the disk");
            drive.store(drive.room() - 1);
            test.assertTrue(storage.insert(server, iron, false).isEmpty()
                            && drive.items().getStackInSlot(0).getCount() == StorageDrive.ITEM_LIMIT,
                    "The last item should complete the drive exactly");
            server.settings().infiniteItemLimit = 7;
            var stock = storage.stock(server).stream().filter(row -> row.stack().is(Items.IRON_INGOT)).findFirst();
            test.assertTrue(stock.isPresent() && stock.get().infinite() && stock.get().count() == 7
                            && storage.extract(server, iron, 10, false).getCount() == 7
                            && storage.insert(server, iron.copyWithCount(64), false).isEmpty()
                            && drive.items().getStackInSlot(0).getCount() == StorageDrive.ITEM_LIMIT,
                    "A saturated drive must honor server limits without changing the stored quantity");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void fluidDriveFreezesAndSurvivesWrenchRemoval(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        var server = powered(test, pos, DeviceType.BEACON_SERVER);
        var block = NetworkContent.STORAGE_DRIVE.get();
        test.setBlock(pos.east(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.east(2), block);
        StorageDrive drive = test.getBlockEntity(pos.east(2));
        drive.bind(new ItemStack(Items.WATER_BUCKET), FluidStack.EMPTY);
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() ->
                test.assertTrue(server.online() && drive.getBlockState().getValue(StorageDriveBlock.CONNECTED)
                        && drive.fluid().is(Fluids.WATER), "A filled bucket must bind its liquid on a bus-connected drive"))
                .thenExecute(() -> {
                    int capacity = StorageDrive.FLUID_LIMIT;
                    var water = new FluidStack(Fluids.WATER, capacity);
                    test.assertTrue(storage.fill(server, water, FluidAction.EXECUTE) == capacity
                                    && storage.fluids(server).getFirst().infinite(),
                            "The disk should accept exactly 10,000 buckets and turn into an infinite source");
                    server.settings().infiniteFluidLimit = 2500;
                    test.assertTrue(storage.drain(server, water, FluidAction.EXECUTE).getAmount() == 2500
                                    && storage.fill(server, water, FluidAction.EXECUTE) == capacity
                                    && storage.fill(server, new FluidStack(Fluids.LAVA, 1000), FluidAction.EXECUTE) == 0
                                    && drive.fluids().getFluidInTank(0).getAmount() == capacity,
                            "The full drive must freeze the amount and reject other liquids");
                    var player = test.makeMockPlayer(GameType.SURVIVAL);
                    var absolute = drive.getBlockPos();
                    var hit = new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false);
                    player.setItemInHand(InteractionHand.MAIN_HAND, AllItems.WRENCH.asStack());
                    var wrench = new UseOnContext(player, InteractionHand.MAIN_HAND, hit);
                    test.assertTrue(block.onSneakWrenched(drive.getBlockState(), wrench).consumesAction(),
                            "The Create wrench must be able to remove the disk");
                    ItemStack drop = player.getInventory().items.stream().filter(stack -> stack.is(block.asItem())).findFirst().orElseThrow();
                    BlockPos replacement = pos.east(2).south();
                    test.setBlock(replacement, block);
                    block.setPlacedBy(test.getLevel(), test.absolutePos(replacement), test.getBlockState(replacement), player, drop);
                    StorageDrive restored = test.getBlockEntity(replacement);
                    test.assertTrue(restored.fluid().is(Fluids.WATER) && restored.fluids().getFluidInTank(0).getAmount() == capacity,
                            "Replacing the wrenched disk must restore both its liquid type and its exact amount");
                }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void driveRetainsDataWhenPlacedFromBlockEntityDataOrCreativeDrop(GameTestHelper test) {
        var block = NetworkContent.STORAGE_DRIVE.get();
        var level = test.getLevel();
        var pos = new BlockPos(4, 2, 4);
        test.setBlock(pos, block);
        StorageDrive drive = test.getBlockEntity(pos);
        drive.bind(new ItemStack(Items.DIAMOND), FluidStack.EMPTY);
        drive.store(12345);
        var blast = new net.minecraft.world.level.storage.loot.LootParams.Builder(level);
        blast.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, Vec3.atCenterOf(drive.getBlockPos()));
        blast.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, ItemStack.EMPTY);
        blast.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_ENTITY, drive);
        blast.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.EXPLOSION_RADIUS, 8.0f);
        ItemStack blastDrop = drive.getBlockState().getDrops(blast).getFirst();
        test.assertTrue(NodeAccess.itemData(blastDrop).getCompound(StorageDrive.DATA).getInt("Amount") == 12345,
                "An explosion drop should retain the contents of the drive");
        var player = test.makeMockPlayer(GameType.CREATIVE);
        var absolute = drive.getBlockPos();
        block.setPlacedBy(level, absolute, drive.getBlockState(), player, block.asItem().getDefaultInstance());
        test.assertTrue(drive.items().getStackInSlot(0).getCount() == 12345,
                "Placement with contents already loaded from block entity data must leave that data intact");
        test.assertTrue(block.onDestroyedByPlayer(drive.getBlockState(), level, absolute, player, false, Fluids.EMPTY.defaultFluidState()),
                "A creative player should be able to remove a bound drive");
        var drops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(absolute).inflate(1));
        test.assertTrue(drops.stream().anyMatch(drop -> drop.getItem().is(block.asItem())
                        && NodeAccess.itemData(drop.getItem()).getCompound(StorageDrive.DATA).getInt("Amount") == 12345),
                "Breaking a bound drive in creative mode must still produce the saved drive");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void beaconMapListsOnlyReachableNetworks(GameTestHelper test) {
        var level = test.getLevel();
        var first = powered(test, new BlockPos(4, 2, 4), DeviceType.ANDESITE_MECHANICAL_BEACON);
        var second = powered(test, new BlockPos(8, 2, 4), DeviceType.ANDESITE_MECHANICAL_BEACON);
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "beacon-map-test"),
                ClientInformation.createDefault());
        var world = NetworkWorld.get(level);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(world.node(first.id()) != null && world.node(first.id()).online()
                        && world.node(second.id()) != null && world.node(second.id()).online(),
                "Both beacons must have registered as online"))
                .thenExecute(() -> {
                    Vec3 firstPoint = world.position(world.node(first.id()));
                    Vec3 secondPoint = world.position(world.node(second.id()));
                    Vec3 away = firstPoint.subtract(secondPoint).normalize();
                    Vec3 source = firstPoint.add(away.scale(15));
                    player.setPos(source);
                    var query = BeaconMapView.query(player, 0, level, null, true);
                    var map = BeaconMapView.build(player, query, BeaconMapView.dimensions(player));
                    var fixtureSignals = map.signals().stream()
                            .filter(signal -> signal.position().equals(firstPoint) || signal.position().equals(secondPoint)).toList();
                    test.assertTrue(fixtureSignals.size() == 2
                                    && fixtureSignals.stream().allMatch(signal -> signal.reachable() == BeaconMapView.BOTH)
                                    && BeaconMapView.direct(first.type(), source, second.type(), secondPoint, true) == 0,
                            "The map should include the directly and indirectly reachable beacons in the same network: " + map.signals());
                    player.setPos(source.add(away.scale(4096)));
                    var disconnected = BeaconMapView.build(player, BeaconMapView.query(player, 0, level, null, true),
                            BeaconMapView.dimensions(player));
                    test.assertTrue(disconnected.signals().isEmpty() && disconnected.networkBounds().isEmpty(),
                            "An unreachable network should not add markers or outlines to the map");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void saturatedRegularContainersDoNotChangeOnServerIo(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos pos = new BlockPos(4, 2, 4);
        var server = powered(test, pos, DeviceType.COPPER_SERVER);
        test.setBlock(pos.east(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.east(2), AllBlocks.FLUID_TANK.get());
        FluidTankBlockEntity tank = test.getBlockEntity(pos.east(2));
        test.startSequence().thenWaitUntil(() -> test.assertTrue(server.online(), "Server must be online"))
                .thenExecute(() -> {
                    var raw = tank.getTankInventory();
                    raw.setCapacity(StorageDrive.FLUID_LIMIT + 1000);
                    raw.setFluid(new FluidStack(Fluids.WATER, StorageDrive.FLUID_LIMIT - 1));
                    var storage = NetworkWorld.get(level).storage;
                    test.assertTrue(!storage.fluids(server).getFirst().infinite()
                                    && storage.fill(server, new FluidStack(Fluids.WATER, 1), FluidAction.EXECUTE) == 1,
                            "An ordinary tank below 10,000 buckets must still be finite");
                    test.assertTrue(storage.fluids(server).getFirst().infinite()
                                    && storage.drain(server, new FluidStack(Fluids.WATER, 1000), FluidAction.EXECUTE).getAmount() == 1000
                                    && storage.fill(server, new FluidStack(Fluids.WATER, 1000), FluidAction.EXECUTE) == 1000
                                    && raw.getFluidAmount() == StorageDrive.FLUID_LIMIT,
                            "A non-drive tank at the threshold must remain unchanged");
                    var inventory = new ItemStackHandler(1);
                    var items = new StorageNetwork.Items(inventory, stack -> true, false, null);
                    inventory.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, StorageDrive.ITEM_LIMIT - 1));
                    test.assertTrue(!items.infinite(0), "A regular slot below 27 million items must remain finite");
                    inventory.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, StorageDrive.ITEM_LIMIT));
                    test.assertTrue(items.infinite(0) && items.extractItem(0, 64, false).getCount() == 64
                                    && items.insertItem(0, new ItemStack(Items.IRON_INGOT, 64), false).isEmpty()
                                    && inventory.getStackInSlot(0).getCount() == StorageDrive.ITEM_LIMIT,
                            "A non-drive item slot at the threshold must also remain unchanged");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageDriveAcceptsAutomationAndCanBeResetAndRebound(GameTestHelper test) {
        var level = test.getLevel();
        var pos = new BlockPos(4, 3, 4);
        var block = NetworkContent.STORAGE_DRIVE.get();
        test.setBlock(pos, block);
        test.setBlock(pos.below(), Blocks.HOPPER);
        StorageDrive drive = test.getBlockEntity(pos);
        var items = level.getCapability(Capabilities.ItemHandler.BLOCK, drive.getBlockPos(), Direction.DOWN);
        var fluids = level.getCapability(Capabilities.FluidHandler.BLOCK, drive.getBlockPos(), Direction.EAST);
        ItemStack gold = new ItemStack(Items.GOLD_INGOT);
        drive.bind(new ItemStack(Items.IRON_INGOT), FluidStack.EMPTY);
        drive.bind(gold, FluidStack.EMPTY);
        test.assertTrue(drive.item().is(Items.GOLD_INGOT) && items.insertItem(0, gold, true).isEmpty()
                && items.getStackInSlot(0).isEmpty() && items.insertItem(0, gold, false).isEmpty(),
                "A cached external item capability should follow an empty drive's selection, with a non-mutating simulation");
        var hopper = (net.minecraft.world.level.block.entity.HopperBlockEntity) test.getBlockEntity(pos.below());
        test.startSequence().thenWaitUntil(() -> test.assertTrue(hopper.getItem(0).is(Items.GOLD_INGOT)
                && items.getStackInSlot(0).isEmpty(), "A hopper must be able to extract from a drive without a server"))
                .thenExecute(() -> {
                    var water = new FluidStack(Fluids.WATER, 1000);
                    drive.bind(new ItemStack(Items.WATER_BUCKET), FluidStack.EMPTY);
                    test.assertTrue(items.insertItem(0, gold, false).is(Items.GOLD_INGOT)
                                    && fluids.fill(water, FluidAction.SIMULATE) == 1000 && fluids.getFluidInTank(0).isEmpty()
                                    && fluids.fill(water, FluidAction.EXECUTE) == 1000
                                    && fluids.drain(water.copyWithAmount(200), FluidAction.EXECUTE).getAmount() == 200,
                            "A cached pipe capability must follow the new sample, rejecting items and honoring finite transfers");
                    drive.store(drive.room());
                    test.assertTrue(fluids.drain(StorageDrive.FLUID_LIMIT + 1000, FluidAction.EXECUTE).getAmount() == StorageDrive.FLUID_LIMIT + 1000
                                    && fluids.fill(water, FluidAction.EXECUTE) == 1000
                                    && fluids.fill(new FluidStack(Fluids.LAVA, 1000), FluidAction.EXECUTE) == 0
                                    && fluids.getFluidInTank(0).getAmount() == StorageDrive.FLUID_LIMIT,
                            "An external fluid connection should supply and accept matching fluid without changing full storage");
                    var tagged = block.asItem().getDefaultInstance();
                    var legacy = new net.minecraft.nbt.CompoundTag();
                    legacy.put("Item", gold.save(level.registryAccess()));
                    legacy.putInt("Amount", Integer.MAX_VALUE);
                    net.minecraft.world.item.component.CustomData.update(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                            tagged, data -> data.put(StorageDrive.DATA, legacy));
                    drive.readContents(legacy, level.registryAccess());
                    test.assertTrue(items.extractItem(0, 100, false).getCount() == gold.getMaxStackSize()
                                    && items.insertItem(0, gold, false).isEmpty()
                                    && items.getStackInSlot(0).getCount() == Integer.MAX_VALUE,
                            "A legacy over-threshold drive must retain its quantity and allow standard-sized external extraction");
                    var recipe = (CraftingRecipe) level.getRecipeManager().byKey(NetworkContent.id("reset_overlimit_storage_drive"))
                            .orElseThrow().value();
                    var input = net.minecraft.world.item.crafting.CraftingInput.of(1, 1, List.of(tagged));
                    test.assertTrue(recipe.matches(input, level), "The recipe must accept a tagged drive by itself");
                    var cleared = recipe.assemble(input, level.registryAccess());
                    test.assertTrue(cleared.is(block.asItem()) && NodeAccess.itemData(cleared).isEmpty()
                            && !cleared.has(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA),
                            "The crafted drive must be fresh, with no preserved contents or binding");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void networkPrefersTheDriveThenTheLargestMatchingSlots(GameTestHelper test) {
        var level = test.getLevel();
        var pos = new BlockPos(5, 2, 5);
        var server = powered(test, pos, DeviceType.BEACON_SERVER);
        var entry = pos.east();
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        for (int distance = 0; distance < 3; distance++) {
            test.setBlock(entry.south(distance), bus);
        }
        test.setBlock(entry.east(), Blocks.CHEST);
        test.setBlock(entry.south(2).east(), Blocks.CHEST);
        test.setBlock(entry.north(), AllBlocks.FLUID_TANK.get());
        test.setBlock(entry.south(3), AllBlocks.FLUID_TANK.get());
        ChestBlockEntity near = test.getBlockEntity(entry.east());
        ChestBlockEntity far = test.getBlockEntity(entry.south(2).east());
        FluidTankBlockEntity shallow = test.getBlockEntity(entry.north());
        FluidTankBlockEntity deep = test.getBlockEntity(entry.south(3));
        var iron = new ItemStack(Items.IRON_INGOT);
        var water = new FluidStack(Fluids.WATER, 100);
        near.setItem(0, iron.copyWithCount(4));
        near.setItem(1, iron.copyWithCount(11));
        far.setItem(2, iron.copyWithCount(26));
        shallow.getTankInventory().setFluid(water.copy());
        deep.getTankInventory().setFluid(water.copyWithAmount(700));
        var world = NetworkWorld.get(level);
        var storage = world.storage;
        test.startSequence().thenWaitUntil(() -> test.assertTrue(storage.stock(server).stream().anyMatch(stock -> stock.count() == 41)
                && storage.fluids(server).stream().anyMatch(stock -> stock.count() == 800), "Both chests and both tanks must be connected"))
                .thenExecute(() -> {
                    test.assertTrue(storage.insert(server, iron.copyWithCount(2), false).isEmpty() && far.getItem(2).getCount() == 28
                                    && storage.extract(server, iron, 5, false).getCount() == 5 && far.getItem(2).getCount() == 23
                                    && near.getItem(0).getCount() == 4 && near.getItem(1).getCount() == 11,
                            "Item I/O must prefer the largest matching slot across the entire network");
                    test.assertTrue(storage.fill(server, water, FluidAction.EXECUTE) == 100 && deep.getTankInventory().getFluidAmount() == 800
                                    && storage.drain(server, water, FluidAction.EXECUTE).getAmount() == 100
                                    && deep.getTankInventory().getFluidAmount() == 700 && shallow.getTankInventory().getFluidAmount() == 100,
                            "Fluid I/O must prefer the fullest matching tank over a nearer one");
                    var driveBlock = NetworkContent.STORAGE_DRIVE.get();
                    test.setBlock(pos.south(), driveBlock);
                    test.setBlock(pos.south(2), driveBlock);
                    StorageDrive itemDrive = test.getBlockEntity(pos.south());
                    StorageDrive liquidDrive = test.getBlockEntity(pos.south(2));
                    itemDrive.bind(iron, FluidStack.EMPTY);
                    liquidDrive.bind(ItemStack.EMPTY, water);
                    itemDrive.store(1);
                    liquidDrive.store(10);
                    test.assertTrue(storage.unpack(server, List.of(iron.copyWithCount(64), iron.copyWithCount(64)), true)
                                    && itemDrive.items().getStackInSlot(0).getCount() == 1
                                    && storage.unpack(server, List.of(iron.copyWithCount(64), iron.copyWithCount(64)), false)
                                    && itemDrive.items().getStackInSlot(0).getCount() == 129 && far.getItem(2).getCount() == 23,
                            "Create unpacking should reserve and deposit all matching stacks in the drive first");
                    test.assertTrue(storage.extract(server, iron, 1, false).getCount() == 1
                                    && itemDrive.items().getStackInSlot(0).getCount() == 128 && far.getItem(2).getCount() == 23
                                    && storage.fill(server, water, FluidAction.EXECUTE) == 100
                                    && storage.drain(server, water, FluidAction.EXECUTE).getAmount() == 100
                                    && liquidDrive.fluids().getFluidInTank(0).getAmount() == 10
                                    && deep.getTankInventory().getFluidAmount() == 700,
                            "A matching drive takes priority over ordinary I/O, even when it contains less");
                    itemDrive.store(itemDrive.room());
                    liquidDrive.store(liquidDrive.room());
                    test.assertTrue(storage.extract(server, iron, 5, false).getCount() == 5 && far.getItem(2).getCount() == 23
                                    && storage.drain(server, water, FluidAction.EXECUTE).getAmount() == 100
                                    && deep.getTankInventory().getFluidAmount() == 700,
                            "A matching unlimited drive is still the first source, before finite containers");
                }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void terminalFillsExactlyOneCarriedBucket(GameTestHelper test) {
        var level = test.getLevel();
        var server = powered(test, new BlockPos(4, 2, 4), DeviceType.COPPER_SERVER);
        var router = powered(test, new BlockPos(5, 2, 7), DeviceType.ANDESITE_ROUTER);
        var terminalPos = new BlockPos(5, 2, 6);
        test.setBlock(terminalPos, NetworkContent.block(DeviceType.NETWORK_TERMINAL));
        PassiveNode terminal = test.getBlockEntity(terminalPos);
        test.setBlock(new BlockPos(5, 2, 4), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(new BlockPos(6, 2, 4), AllBlocks.FLUID_TANK.get());
        FluidTankBlockEntity tank = test.getBlockEntity(new BlockPos(6, 2, 4));
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "bucket-test"),
                ClientInformation.createDefault());
        player.setPos(Vec3.atCenterOf(terminal.getBlockPos()));
        terminal.settings().router = router.id();
        terminal.settings().destination = server.id();
        server.settings().router = router.id();
        var world = NetworkWorld.get(level);
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(server.online() && world.node(server.id()) == server
                            && world.node(router.id()) != null && world.node(router.id()).online()
                            && world.node(terminal.id()) == terminal,
                    "Storage, routing and the terminal must be registered");
        }).thenExecute(() -> {
            try {
                var constructor = NetworkMenu.class.getDeclaredConstructor(int.class, net.minecraft.world.entity.player.Inventory.class,
                        NetworkMenu.Mode.class, ServerPlayer.class, NetworkNode.class, java.util.function.Supplier.class, UUID.class);
                constructor.setAccessible(true);
                NetworkMenu menu = constructor.newInstance(1, player.getInventory(), NetworkMenu.Mode.TERMINAL, player, terminal, null, null);
                var withdraw = NetworkMenu.class.getDeclaredMethod("withdrawFluid", FluidStack.class);
                withdraw.setAccessible(true);
                var tankInventory = tank.getTankInventory();
                FluidStack water = new FluidStack(Fluids.WATER, 1);
                menu.setCarried(new ItemStack(Items.BUCKET, 2));
                tankInventory.setFluid(water.copyWithAmount(999));
                withdraw.invoke(menu, water);
                test.assertTrue(tankInventory.getFluidAmount() == 999 && menu.getCarried().getCount() == 2,
                        "A carried bucket cannot be consumed by a fractional withdrawal");
                tankInventory.setFluid(water.copyWithAmount(2000));
                withdraw.invoke(menu, water);
                test.assertTrue(tankInventory.getFluidAmount() == 1000 && menu.getCarried().isEmpty()
                                && player.getInventory().countItem(Items.BUCKET) == 1,
                        "A click must take one bucket and preserve all spare empty buckets: tank="
                                + tankInventory.getFluidAmount() + " carried=" + menu.getCarried()
                                + " spare=" + player.getInventory().countItem(Items.BUCKET));
                var saved = new net.minecraft.nbt.CompoundTag();
                world.transfers.save(saved, level.registryAccess());
                var jobs = saved.getList("Transfers", net.minecraft.nbt.Tag.TAG_COMPOUND);
                test.assertTrue(jobs.stream().map(net.minecraft.nbt.CompoundTag.class::cast)
                                .anyMatch(job -> job.hasUUID("Owner") && job.getUUID("Owner").equals(player.getUUID())
                                        && ItemStack.parseOptional(level.registryAccess(), job.getCompound("Item")).is(Items.WATER_BUCKET)
                                        && FluidStack.parseOptional(level.registryAccess(), job.getCompound("Fluid")).getAmount() == 1000),
                        "The transport must carry one full water bucket");
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Could not invoke the server terminal fixture", error);
            }
        }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void allDomainRouterAndDriveHaveCorrectRecipesAndMiningTiers(GameTestHelper test) {
        var recipes = test.getLevel().getRecipeManager();
        var router = (SequencedAssemblyRecipe) recipes.byKey(NetworkContent.id("dimensional_router")).orElseThrow().value();
        var drive = (SequencedAssemblyRecipe) recipes.byKey(NetworkContent.id("overlimit_storage_drive")).orElseThrow().value();
        test.assertTrue(router.getLoops() == 3 && router.getSequence().size() == 3
                        && router.getResultItem(test.getLevel().registryAccess()).getRarity() == net.minecraft.world.item.Rarity.EPIC,
                "The all-domain router should be epic and use three deployments for three loops");
        test.assertTrue(drive.getLoops() == 32 && drive.getSequence().size() == 4, "The drive recipe must include 32 pressing cycles");
        var playersPick = new ItemStack(Items.IRON_PICKAXE);
        var diamond = new ItemStack(Items.DIAMOND_PICKAXE);
        for (DeviceType type : DeviceType.values()) {
            var state = NetworkContent.block(type).defaultBlockState();
            boolean potato = type == DeviceType.POTATO_SERVER;
            test.assertTrue(new ItemStack(Items.STONE_PICKAXE).isCorrectToolForDrops(state) == potato
                            && playersPick.isCorrectToolForDrops(state) != type.requiresDiamondPickaxe()
                            && diamond.isCorrectToolForDrops(state),
                    "Incorrect mining tier for " + type.id);
        }
        var driveState = NetworkContent.STORAGE_DRIVE.get().defaultBlockState();
        test.assertTrue(!playersPick.isCorrectToolForDrops(driveState) && diamond.isCorrectToolForDrops(driveState),
                "Removing the storage drive with a pickaxe must require diamond");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void nativePackagerFillsMultipleSlotsFromCreativeCrate(GameTestHelper test) {
        BlockPos pos = new BlockPos(5, 2, 4);
        PoweredNode server = powered(test, pos, DeviceType.ANDESITE_SERVER);
        test.setBlock(pos.east(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.east(2), AllBlocks.CREATIVE_CRATE.get());
        CreativeCrateBlockEntity crate = test.getBlockEntity(pos.east(2));
        var iron = new ItemStack(Items.IRON_INGOT);
        crate.getBehaviour(FilteringBehaviour.TYPE).setFilter(iron);
        var chestPos = pos.east().north();
        test.setBlock(chestPos, Blocks.CHEST);
        ChestBlockEntity chest = test.getBlockEntity(chestPos);
        chest.setItem(0, iron.copyWithCount(19));
        test.setBlock(pos.south(), AllBlocks.PACKAGER.getDefaultState().setValue(PackagerBlock.FACING, Direction.SOUTH));
        PackagerBlockEntity packager = test.getBlockEntity(pos.south());
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(packager.getAvailableItems().getCountOf(iron) == BigItemStack.INF,
                    "Create should read its infinite-stock marker through the server");
        }).thenExecute(() -> {
            server.settings().infiniteItemLimit = 130;
            test.assertTrue(packager.getAvailableItems().getCountOf(iron) == 130,
                    "Create should quote the server's configured limit");
            test.assertTrue(storage.extract(server, iron, 200, true).getCount() == 130,
                    "Network stock simulation should count more than one stack");
            packager.attemptToSend(null);
            test.assertTrue(PackageItem.isPackage(packager.heldBox), "The native packager should form a parcel");
            var contents = PackageItem.getContents(packager.heldBox);
            test.assertTrue(contents.getStackInSlot(0).getCount() == 64 && contents.getStackInSlot(1).getCount() == 64
                    && contents.getStackInSlot(2).getCount() == 2, "The parcel should hold 64 + 64 + 2 iron ingots");
            test.assertTrue(storage.extract(server, iron, 130, true).getCount() == 130 && chest.getItem(0).getCount() == 19,
                    "Create packing should leave both the virtual supply and the matching physical chest untouched");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void twoServersShareFilteredStorageAndTheInterfaceLights(GameTestHelper test) {
        BlockPos accessPos = new BlockPos(8, 2, 5);
        BlockPos westPos = accessPos.west(3);
        BlockPos eastPos = accessPos.east(3);
        PoweredNode west = powered(test, westPos, DeviceType.ANDESITE_SERVER);
        PoweredNode east = powered(test, eastPos, DeviceType.ANDESITE_SERVER);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        for (BlockPos pos : List.of(accessPos.west(), accessPos.west(2), accessPos.east(), accessPos.east(2))) {
            test.setBlock(pos, bus);
        }
        var accessBlock = NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE);
        test.setBlock(accessPos, accessBlock.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH));
        test.setBlock(accessPos.south(), Blocks.CHEST);
        ChestBlockEntity chest = test.getBlockEntity(accessPos.south());
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        chest.setItem(0, iron.copyWithCount(12));
        chest.setItem(1, new ItemStack(Items.DIRT, 7));
        PassiveNode filter = test.getBlockEntity(accessPos);
        filter.getBehaviour(FilteringBehaviour.TYPE).setFilter(iron);
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() -> {
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.SERVER_CONNECTED, true);
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.CONTAINER_CONNECTED, true);
            for (PoweredNode server : List.of(west, east)) {
                test.assertTrue(storage.stock(server).size() == 1 && storage.stock(server).getFirst().count() == 12,
                        "Each server should see the shared chest through its filter");
            }
        }).thenExecute(() -> {
            test.assertTrue(storage.extract(west, iron, 4, false).getCount() == 4
                    && storage.stock(east).getFirst().count() == 8, "Both servers must use the same physical stack");
            test.assertTrue(test.getLevel().getCapability(Capabilities.ItemHandler.BLOCK, filter.pos(), Direction.UP) == null,
                    "The filter interface must remain a passive connector");
            ItemStack list = AllItems.FILTER.asStack();
            list.set(AllDataComponents.FILTER_ITEMS, ItemContainerContents.fromItems(List.of(iron,
                    iron.copyWithCount(2), new ItemStack(Items.COPPER_INGOT))));
            filter.getBehaviour(FilteringBehaviour.TYPE).setFilter(list);
            for (PoweredNode server : List.of(west, east)) {
                var capacity = storage.capacity(server).items();
                test.assertTrue(capacity.slots() == 2 && capacity.emptySlots() == 1,
                        "A whitelist counts distinct listed items across both servers");
            }
            list = list.copy();
            list.set(AllDataComponents.FILTER_ITEMS_BLACKLIST, true);
            filter.getBehaviour(FilteringBehaviour.TYPE).setFilter(list);
            test.assertTrue(storage.capacity(west).items().slots() == 27, "A blacklist retains physical slot counts");
            test.setBlock(westPos, Blocks.AIR);
        }).thenIdle(22).thenExecute(() -> {
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.SERVER_CONNECTED, true);
            test.setBlock(eastPos, Blocks.AIR);
        }).thenWaitUntil(() -> {
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.SERVER_CONNECTED, false);
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.CONTAINER_CONNECTED, true);
        }).thenExecute(() -> test.setBlock(accessPos.south(), Blocks.AIR)).thenWaitUntil(() -> {
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.SERVER_CONNECTED, false);
            test.assertBlockProperty(accessPos, AccessInterfaceBlock.CONTAINER_CONNECTED, false);
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void unlimitedStockBypassesPhysicalStorageAndPreservesFilters(GameTestHelper test) {
        BlockPos pos = new BlockPos(6, 2, 5);
        PoweredNode server = powered(test, pos, DeviceType.BEACON_SERVER);
        BlockPos entry = pos.east();
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        for (BlockPos cable : List.of(entry, entry.south(), entry.south(2))) {
            test.setBlock(cable, bus);
        }
        test.setBlock(entry.east(), AllBlocks.CREATIVE_CRATE.get());
        test.setBlock(entry.north(), AllBlocks.CREATIVE_FLUID_TANK.get());
        test.setBlock(entry.south(2).east(), Blocks.CHEST);
        test.setBlock(entry.south(2).west(), AllBlocks.FLUID_TANK.get());
        CreativeCrateBlockEntity crate = test.getBlockEntity(entry.east());
        FluidTankBlockEntity creative = test.getBlockEntity(entry.north());
        ChestBlockEntity chest = test.getBlockEntity(entry.south(2).east());
        FluidTankBlockEntity tank = test.getBlockEntity(entry.south(2).west());
        var iron = new ItemStack(Items.IRON_INGOT);
        crate.getBehaviour(FilteringBehaviour.TYPE).setFilter(iron);
        chest.setItem(0, iron.copyWithCount(9));
        var water = new FluidStack(Fluids.WATER, 1000);
        ((CreativeSmartFluidTank) creative.getTankInventory()).setContainedFluid(water);
        tank.getTankInventory().fill(water.copyWithAmount(800), FluidAction.EXECUTE);
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() -> {
            var capacity = storage.capacity(server);
            test.assertTrue(capacity.items().equals(new StorageNetwork.ItemCapacity(9, 27 * 64, 26, 27))
                    && capacity.fluids().equals(new StorageNetwork.FluidCapacity(800, tank.getTankInventory().getCapacity(), 0, 1)),
                    "The capacity must only include the physical chest and regular tank");
        }).thenExecute(() -> {
            var crateInventory = storage.itemHandlers(server).stream().filter(handler -> handler.infinite(0))
                    .findFirst().orElseThrow();
            var diamond = new ItemStack(Items.DIAMOND);
            test.assertTrue(crateInventory.insertItem(0, diamond, true).is(Items.DIAMOND)
                    && crateInventory.insertItem(0, diamond, false).is(Items.DIAMOND),
                    "A creative crate must refuse a different item in simulation and execution");
            test.assertTrue(storage.insert(server, iron.copyWithCount(27), true).isEmpty()
                    && storage.insert(server, iron.copyWithCount(27), false).isEmpty()
                    && chest.getItem(0).getCount() == 9, "Incoming infinite stock must skip finite storage");
            var lava = new FluidStack(Fluids.LAVA, 1000);
            test.assertTrue(storage.fill(server, lava, FluidAction.SIMULATE) == 0
                    && storage.fill(server, lava, FluidAction.EXECUTE) == 0, "Lava must not be voided by an infinite water tank");
            server.settings().infiniteItemLimit = 7;
            server.settings().infiniteFluidLimit = 600;
            var extracted = storage.takeItems(server, iron, 10, false);
            test.assertTrue(extracted.virtual() && extracted.stack().getCount() == 7 && chest.getItem(0).getCount() == 9
                            && storage.stock(server).getFirst().count() == 7,
                    "Unlimited items must never drain finite stock, even after the per-request limit is reached");
            test.assertTrue(storage.restoreItems(server, iron.copyWithCount(3)).getCount() == 3
                            && chest.getItem(0).getCount() == 9,
                    "A returned physical item must stay available for recovery if its resource is now virtual");
            test.assertTrue(storage.fill(server, water, FluidAction.EXECUTE) == 1000
                            && storage.drain(server, water, FluidAction.EXECUTE).getAmount() == 600
                            && storage.fluids(server).getFirst().count() == 600
                            && tank.getTankInventory().getFluidAmount() == 800,
                    "Unlimited fluids must generate and void virtually without touching finite tanks or evading the limit");
        }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void classifiedInfiniteItemSlotsNeverCallPhysicalOperations(GameTestHelper test) {
        var raw = new ItemStackHandler(1) {
            @Override public boolean isItemValid(int slot, ItemStack stack) { throw new AssertionError("Unexpected insertion validation"); }
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) { throw new AssertionError("Unexpected insertion"); }
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) { throw new AssertionError("Unexpected extraction"); }
        };
        var iron = new ItemStack(Items.IRON_INGOT, 2);
        raw.setStackInSlot(0, iron.copy());
        var supply = new dev.createnetworklogistics.api.InfiniteSupply() {
            @Override public boolean itemSlot(int slot) { return slot == 0; }
        };
        var items = new StorageNetwork.Items(raw, stack -> true, false, supply);
        test.assertTrue(items.isItemValid(0, iron) && items.extractItem(0, 20, true).getCount() == 20
                        && items.extractItem(0, 20, false).getCount() == 20
                        && items.insertItem(0, iron, true).isEmpty() && items.insertItem(0, iron, false).isEmpty()
                        && raw.getStackInSlot(0).getCount() == 2,
                "An explicitly infinite slot must simulate and execute without calling its physical inventory");
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void cancelledVirtualWithdrawalsDoNotRefillStorageAfterReload(GameTestHelper test) {
        var level = test.getLevel();
        var world = NetworkWorld.get(level);
        var pos = new BlockPos(5, 2, 5);
        var server = powered(test, pos, DeviceType.BEACON_SERVER);
        var router = powered(test, pos.west(2), DeviceType.ANDESITE_ROUTER);
        var entry = pos.east();
        test.setBlock(entry, NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(entry.east(), Blocks.CHEST);
        test.setBlock(entry.north(), AllBlocks.CREATIVE_CRATE.get());
        test.setBlock(entry.south(), AllBlocks.FLUID_TANK.get());
        test.setBlock(entry.above(), AllBlocks.CREATIVE_FLUID_TANK.get());
        ChestBlockEntity chest = test.getBlockEntity(entry.east());
        CreativeCrateBlockEntity crate = test.getBlockEntity(entry.north());
        FluidTankBlockEntity tank = test.getBlockEntity(entry.south());
        FluidTankBlockEntity creative = test.getBlockEntity(entry.above());
        var iron = new ItemStack(Items.IRON_INGOT);
        var water = new FluidStack(Fluids.WATER, 1000);
        chest.setItem(0, iron.copyWithCount(9));
        crate.getBehaviour(FilteringBehaviour.TYPE).setFilter(iron);
        tank.getTankInventory().setFluid(water.copyWithAmount(800));
        ((CreativeSmartFluidTank) creative.getTankInventory()).setContainedFluid(water.copy());
        test.startSequence().thenWaitUntil(() -> test.assertTrue(world.storage.stock(server).stream().anyMatch(StorageNetwork.Stock::infinite)
                && world.storage.fluids(server).stream().anyMatch(StorageNetwork.FluidStock::infinite)
                && world.node(router.id()) != null && world.node(router.id()).online(), "Virtual sources and the router must be online"))
                .thenExecute(() -> {
                    var owner = UUID.randomUUID();
                    var from = Transfers.Endpoint.node(server);
                    var to = new Transfers.Endpoint(null, owner, router.id());
                    var route = List.<NetworkNode>of(world.node(router.id()));
                    var pending = new Transfers(world);
                    test.assertTrue(pending.withdrawItems(from, to, world.storage.takeItems(server, iron, 4, false), route, level, null),
                            "A generated item request should queue normally");
                    pending.fluidContainer(from, to, owner, world.storage.takeFluid(server, water, FluidAction.EXECUTE),
                            new ItemStack(Items.WATER_BUCKET), new StorageNetwork.Withdrawal<>(new ItemStack(Items.BUCKET), false),
                            false, null, route, level);
                    var tag = new net.minecraft.nbt.CompoundTag();
                    pending.save(tag, level.registryAccess());
                    test.setBlock(entry.north(), Blocks.AIR);
                    test.setBlock(entry.above(), Blocks.AIR);
                    world.invalidateStorage();
                    var restored = new Transfers(world);
                    restored.load(tag, level.registryAccess());
                    restored.nodeRemoved(router.id());
                    restored.tick(level, level.getGameTime());
                    test.assertTrue(chest.getItem(0).getCount() == 9 && tank.getTankInventory().getFluidAmount() == 800,
                            "Cancelling saved generated stock must never return it as physical inventory after the source disappears");
                    var remaining = new net.minecraft.nbt.CompoundTag();
                    restored.save(remaining, level.registryAccess());
                    var recovery = remaining.getList("Recovery", net.minecraft.nbt.Tag.TAG_COMPOUND);
                    test.assertTrue(recovery.size() == 1 && ItemStack.parseOptional(level.registryAccess(),
                            recovery.getCompound(0).getCompound("Item")).is(Items.BUCKET),
                            "The real original bucket must still be recoverable");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void multiContactVaultContributesOnlyOneInventoryAndCountsEmptySlots(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(4, 2, 5);
        PoweredNode server = powered(test, serverPos, DeviceType.ANDESITE_SERVER);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        for (int distance = 1; distance <= 4; distance++) {
            test.setBlock(serverPos.east(distance), bus);
        }
        BlockPos first = serverPos.east(2).south(2);
        var vault = AllBlocks.ITEM_VAULT.getDefaultState().setValue(ItemVaultBlock.HORIZONTAL_AXIS, Direction.Axis.X);
        for (int part = 0; part < 3; part++) {
            test.setBlock(first.east(part).north(), bus);
            test.setBlock(first.east(part), vault);
        }
        var storage = NetworkWorld.get(test.getLevel()).storage;
        var parts = List.of(first, first.east(), first.east(2)).stream()
                .map(pos -> (ItemVaultBlockEntity) test.getBlockEntity(pos)).toList();
        int slots = parts.stream().mapToInt(part -> part.getInventoryOfBlock().getSlots()).sum();
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(parts.getLast().getController().equals(parts.getFirst().getBlockPos()),
                    "All parts must form one Create vault");
            var capacity = storage.capacity(server).items();
            test.assertTrue(capacity.equals(new StorageNetwork.ItemCapacity(0, 64L * slots, slots, slots)),
                    "Three bus connections must contribute a single vault's slots and capacity");
        }).thenExecute(() -> {
            test.setBlock(first.north(), Blocks.AIR);
            for (var part : parts) {
                var inventory = part.getInventoryOfBlock();
                for (int slot = 0; slot < inventory.getSlots(); slot++) {
                    inventory.setStackInSlot(slot, new ItemStack(Items.IRON_INGOT));
                }
            }
        }).thenWaitUntil(() -> {
            var capacity = storage.capacity(server).items();
            test.assertTrue(capacity.equals(new StorageNetwork.ItemCapacity(slots, 64L * slots, 0, slots)),
                    "Side segments should still expose the whole vault, with no empty slots");
            test.assertTrue(storage.stock(server).getFirst().count() == slots
                    && storage.insert(server, new ItemStack(Items.GOLD_INGOT), true).is(Items.GOLD_INGOT),
                    "All occupied slots only have space for matching item stacks");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageBusConnectsToServerTopButNotFront(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(6, 2, 5);
        PoweredNode server = powered(test, serverPos, DeviceType.ANDESITE_SERVER);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS).defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.EAST);
        BlockPos topBus = serverPos.above();
        BlockPos frontBus = serverPos.north();
        test.setBlock(topBus, bus);
        test.setBlock(frontBus, bus);
        for (BlockPos busPos : List.of(topBus, frontBus)) {
            test.setBlock(busPos.east(), Blocks.CHEST);
            ChestBlockEntity chest = test.getBlockEntity(busPos.east());
            chest.setItem(0, new ItemStack(Items.IRON_INGOT, 7));
        }
        test.succeedWhen(() -> {
            test.assertTrue(server.getBlockState().getValue(BlockStateProperties.UP), "The server should detect the bus on top");
            test.assertTrue(!server.getBlockState().getValue(BlockStateProperties.NORTH), "The server front should stay clear");
            PassiveNode attached = test.getBlockEntity(topBus);
            PassiveNode blocked = test.getBlockEntity(frontBus);
            test.assertTrue(attached.getBlockState().getValue(BlockStateProperties.DOWN), "The top bus should extend into the server");
            test.assertTrue(!blocked.getBlockState().getValue(BlockStateProperties.SOUTH), "The front bus should stay disconnected");
            var world = NetworkWorld.get(test.getLevel());
            test.assertTrue(world.storage.stock(server).stream().mapToLong(StorageNetwork.Stock::count).sum() == 7,
                    "Only the chest through the allowed bus face should join the inventory");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageBusRejectsDevicesButConnectsToInsetStorage(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(4, 2, 4);
        BlockPos busPos = serverPos.east();
        var server = powered(test, serverPos, DeviceType.ANDESITE_SERVER);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS).defaultBlockState();
        test.setBlock(busPos, bus.setValue(BlockStateProperties.NORTH, true).setValue(BlockStateProperties.SOUTH, true)
                .setValue(BlockStateProperties.UP, true));
        test.setBlock(busPos.north(), NetworkContent.block(DeviceType.NETWORK_TICKER));
        test.setBlock(busPos.south(), NetworkContent.block(DeviceType.ANDESITE_ROUTER));
        test.setBlock(busPos.east(), Blocks.CHEST);
        test.setBlock(busPos.above(), AllBlocks.PACKAGER.get());
        PackagerBlockEntity packager = test.getBlockEntity(busPos.above());
        packager.heldBox = PackageItem.containing(List.of(new ItemStack(Items.GOLD_INGOT, 8)));
        var fluidPackager = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("fluidlogistics", "fluid_packager"));
        fluidPackager.ifPresent(block -> test.setBlock(busPos.below(), block));
        ChestBlockEntity chest = test.getBlockEntity(busPos.east());
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 11));
        test.succeedWhen(() -> {
            test.assertBlockProperty(busPos, BlockStateProperties.NORTH, false);
            test.assertBlockProperty(busPos, BlockStateProperties.SOUTH, false);
            test.assertBlockProperty(busPos, BlockStateProperties.UP, false);
            if (fluidPackager.isPresent()) {
                test.assertBlockProperty(busPos, BlockStateProperties.DOWN, false);
                test.assertTrue(StorageConnections.rejectsBus(test.getBlockState(busPos.below())),
                        "Fluid Logistics packagers must also be rejected as storage endpoints");
            }
            test.assertBlockProperty(busPos, BlockStateProperties.WEST, true);
            test.assertBlockProperty(busPos, BlockStateProperties.EAST, true);
            var level = test.getLevel();
            test.assertTrue(level.getCapability(Capabilities.ItemHandler.BLOCK, test.absolutePos(busPos.north()),
                            Direction.SOUTH) == null,
                    "The ticker must refuse its directly adjacent bus face");
            test.assertTrue(StorageBusBlock.endpointRecess(level, test.absolutePos(busPos), Direction.EAST) == 1d / 16
                            && NetworkWorld.get(level).storage.stock(server).stream().mapToLong(StorageNetwork.Stock::count).sum() == 11
                            && PackageItem.isPackage(packager.heldBox),
                    "The bus must read its inset chest while keeping the adjacent packager out of storage");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void restoredDimensionWideRouterCoversItsDimension(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        var router = powered(test, pos, DeviceType.DIMENSIONAL_ROUTER);
        test.succeedWhen(() -> {
            var level = test.getLevel();
            var remote = new Vec3(20_000_000, 310, -20_000_000);
            test.assertTrue(router.online() && Routes.covers(router, level, remote),
                    "The restored router must have unlimited local coverage");
            var other = level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
            if (other != null && other != level) {
                test.assertTrue(!Routes.covers(router, other, remote),
                        "The router must still require an interdimensional beacon route");
            }
            var id = NetworkContent.id("dimensional_router");
            test.assertTrue(level.getRecipeManager().byKey(id).isPresent()
                            && NetworkContent.block(DeviceType.DIMENSIONAL_ROUTER).asItem() instanceof RouterItem,
                    "The old router id should once again have a registered item and crafting recipe");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageBusDiscoversContainerFacesAndDetaches(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(4, 2, 4);
        PoweredNode server = powered(test, serverPos, DeviceType.ANDESITE_SERVER);
        BlockPos bus = serverPos.east();
        BlockPos directChest = bus.north();
        BlockPos access = bus.east();
        BlockPos attachedChest = access.east();
        for (BlockPos cable : List.of(bus, bus.above(), directChest.above())) {
            test.setBlock(cable, NetworkContent.block(DeviceType.SERVER_STORAGE_BUS).defaultBlockState()
                    .setValue(BlockStateProperties.FACING, Direction.WEST));
        }
        test.setBlock(access, NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE).defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.EAST));
        for (BlockPos container : List.of(directChest, attachedChest)) {
            test.setBlock(container, Blocks.CHEST);
            ChestBlockEntity chest = test.getBlockEntity(container);
            chest.setItem(0, new ItemStack(Items.IRON_INGOT, 7));
        }
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.startSequence().thenWaitUntil(() -> {
            test.assertBlockProperty(bus, BlockStateProperties.NORTH, true);
            test.assertBlockProperty(directChest.above(), BlockStateProperties.DOWN, true);
            test.assertTrue(storage.stock(server).stream().mapToLong(StorageNetwork.Stock::count).sum() == 14,
                    "Both containers should join the network and the chest with two connections must only count once");
        }).thenExecute(() -> test.setBlock(directChest, Blocks.AIR)).thenWaitUntil(() -> {
            test.assertBlockProperty(bus, BlockStateProperties.NORTH, false);
            test.assertBlockProperty(directChest.above(), BlockStateProperties.DOWN, false);
            test.assertTrue(storage.stock(server).stream().mapToLong(StorageNetwork.Stock::count).sum() == 7,
                    "Only the chest behind the storage interface should remain accessible");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageInterfaceUsesTheTexturedSlotsAndCreateFilters(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(4, 2, 4);
        PoweredNode server = powered(test, serverPos, DeviceType.ANDESITE_SERVER);
        BlockPos bus = serverPos.east();
        BlockPos access = bus.east();
        BlockPos container = access.east();
        test.setBlock(bus, NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(access, NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE).defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.EAST));
        test.setBlock(container, Blocks.CHEST);
        ChestBlockEntity chest = test.getBlockEntity(container);
        chest.setItem(0, new ItemStack(Items.STONE, 8));
        chest.setItem(1, new ItemStack(Items.DIRT, 7));
        var storage = NetworkWorld.get(test.getLevel()).storage;
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var pos = test.absolutePos(access);
        PassiveNode node = test.getBlockEntity(access);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(storage.stock(server).size() == 2,
                "An empty texture slot should admit all attached items")).thenExecute(() -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE, 2));
            clickFilter(player, pos, Direction.NORTH);
            var filter = node.getBehaviour(FilteringBehaviour.TYPE);
            test.assertTrue(filter.getFilter().isEmpty(), "The side with the lights is outside the filter slot");
            clickFilter(player, pos, Direction.WEST);
            test.assertTrue(filter.getFilter().is(Items.STONE) && player.getMainHandItem().getCount() == 2,
                    "Front slot should use the held block as a filter sample without consuming it");
            test.assertTrue(storage.stock(server).size() == 1 && storage.stock(server).getFirst().stack().is(Items.STONE),
                    "The sample on the front should restrict the server inventory");
            test.assertTrue(storage.insert(server, new ItemStack(Items.DIRT), false).is(Items.DIRT)
                    && storage.extract(server, new ItemStack(Items.DIRT), 1, false).isEmpty(),
                    "Filtered inventory should reject both inserting and extracting nonmatches");
            ItemStack listFilter = AllItems.FILTER.asStack();
            listFilter.set(AllDataComponents.FILTER_ITEMS, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIRT))));
            player.setItemInHand(InteractionHand.MAIN_HAND, listFilter);
            clickFilter(player, pos, Direction.UP);
            test.assertTrue(AllItems.FILTER.isIn(filter.getFilter()) && player.getMainHandItem().isEmpty(),
                    "The top slot should exchange the sample for a configured Create filter");
            test.assertTrue(storage.stock(server).size() == 1 && storage.stock(server).getFirst().stack().is(Items.DIRT),
                    "The configured Create filter should match its stored whitelist");
            clickFilter(player, pos, Direction.WEST);
            test.assertTrue(filter.getFilter().isEmpty() && player.getInventory().countItem(AllItems.FILTER.get()) == 1,
                    "Clearing the shared slot via the opposite entry should return the filter once");
            test.assertTrue(storage.stock(server).size() == 2, "Clearing the slot should restore unfiltered access");
        }).thenSucceed();
    }

    private static void clickFilter(net.minecraft.world.entity.player.Player player, BlockPos pos, Direction side) {
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(side, 0.5), side, pos, false);
        NeoForge.EVENT_BUS.post(new PlayerInteractEvent.RightClickBlock(player, InteractionHand.MAIN_HAND, pos, hit));
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void storageInterfaceFiltersBusWhenMountedOnTheServer(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        PoweredNode server = storage(test, pos, DeviceType.ANDESITE_SERVER, 21);
        PassiveNode access = test.getBlockEntity(pos.east());
        ChestBlockEntity filtered = test.getBlockEntity(pos.east(3));
        filtered.setItem(1, new ItemStack(Items.DIRT, 7));
        access.getBehaviour(FilteringBehaviour.TYPE).setFilter(new ItemStack(Items.IRON_INGOT));
        test.setBlock(pos.south(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        test.setBlock(pos.south(2), Blocks.BARREL);
        net.minecraft.world.level.block.entity.BarrelBlockEntity unfiltered = test.getBlockEntity(pos.south(2));
        unfiltered.setItem(0, new ItemStack(Items.DIRT, 11));
        var storage = NetworkWorld.get(test.getLevel()).storage;
        test.succeedWhen(() -> {
            long dirt = storage.stock(server).stream().filter(entry -> entry.stack().is(Items.DIRT))
                    .mapToLong(StorageNetwork.Stock::count).sum();
            test.assertTrue(dirt == 11, "Only the directly connected barrel should report dirt");
            test.assertTrue(storage.extract(server, new ItemStack(Items.DIRT), 20, true).getCount() == 11,
                    "Simulated extraction must exclude dirt behind the server-mounted filter");
            test.assertTrue(storage.extract(server, new ItemStack(Items.DIRT), 20, false).getCount() == 11
                    && filtered.getItem(1).getCount() == 7, "The server must leave the filtered-out dirt untouched");
        });
    }

    @GameTest(template = "test_area")
    public static void storagePartsPlaceAgainstInteractiveBlocks(GameTestHelper test) {
        var level = test.getLevel();
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "placement-test"),
                ClientInformation.createDefault());
        var access = NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE);
        var bus = NetworkContent.block(DeviceType.SERVER_STORAGE_BUS);
        var router = NetworkContent.block(DeviceType.ANDESITE_ROUTER);
        var targets = List.of(Blocks.CHEST, Blocks.FURNACE, Blocks.CRAFTING_TABLE, router);
        var faces = List.of(Direction.EAST, Direction.WEST, Direction.UP, Direction.SOUTH);
        for (int i = 0; i < targets.size(); i++) {
            BlockPos pos = new BlockPos(3 + 4 * i, 2, 5);
            test.setBlock(pos, targets.get(i));
            var connector = i == 0 ? bus : access;
            ItemStack stack = connector.asItem().getDefaultInstance();
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            BlockPos clicked = test.absolutePos(pos);
            Direction side = faces.get(i);
            var hit = new BlockHitResult(Vec3.atCenterOf(clicked).relative(side, 0.5), side, clicked, false);
            test.assertTrue(player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND, hit).consumesAction(),
                    "A storage part should place normally against an interactive block");
            test.assertTrue(player.containerMenu == player.inventoryMenu, "Placing a storage part must keep the clicked block's menu closed");
            test.assertTrue(level.getBlockState(clicked.relative(side)).is(connector)
                    && level.getBlockState(clicked.relative(side)).getValue(BlockStateProperties.FACING) == side.getOpposite(),
                    "The rear should face the block used for placement");
        }
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void whitelistProtectsTheEndpointsAndAllowsPrivateRelayRouters(GameTestHelper test) {
        var level = test.getLevel();
        PoweredNode left = powered(test, new BlockPos(3, 2, 4), DeviceType.ANDESITE_ROUTER);
        PoweredNode middle = powered(test, new BlockPos(8, 2, 4), DeviceType.ANDESITE_ROUTER);
        PoweredNode right = powered(test, new BlockPos(13, 2, 4), DeviceType.ANDESITE_ROUTER);
        PoweredNode server = powered(test, new BlockPos(13, 2, 6), DeviceType.ANDESITE_SERVER);
        UUID player = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        left.settings().owner = player;
        middle.settings().owner = owner;
        right.settings().owner = owner;
        right.settings().shared = true;
        server.settings().owner = owner;
        left.settings().router = middle.id();
        right.settings().router = middle.id();
        server.settings().router = right.id();
        left.changed();
        middle.changed();
        right.changed();
        var world = NetworkWorld.get(level);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(left.online() && middle.online() && right.online()
                && server.online() && world.node(server.id()) == server
                && java.util.stream.Stream.of(left, middle, right).map(router -> world.node(router.id()))
                        .allMatch(router -> router != null && router.online()), "Devices must be running")).thenExecute(() -> {
            var path = List.of(left.id(), middle.id(), right.id());
            test.assertTrue(Routes.path(world, world.node(left.id()), world.node(right.id()), player).stream().map(NetworkNode::id).toList().equals(path),
                    "A private intermediate router should forward without granting the player access to it");
            var source = Transfers.Endpoint.node(left);
            var target = Transfers.Endpoint.node(server);
            test.assertTrue(world.transfers.route(source, target, level).isEmpty(), "A private server must still deny access");
            server.settings().whitelist.put(player, "visitor");
            test.assertTrue(world.transfers.route(source, target, level).stream().map(NetworkNode::id).toList().equals(path),
                    "The authorized server should be reachable through the terminal's own router");
            var saved = new net.minecraft.nbt.CompoundTag();
            server.settings().write(saved);
            var restored = new NetworkNode.Settings();
            restored.read(saved);
            test.assertTrue(restored.listed(owner) && restored.listed(player) && !restored.editable(player),
                    "The placer and members should persist while only the owner manages settings");
        }).thenSucceed();
    }

    @GameTest(template = "test_area")
    public static void devicePlacementAndCreateWrenchFollowPlayerInput(GameTestHelper test) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var level = test.getLevel();
        BlockPos pos = new BlockPos(5, 2, 5);
        BlockPos absolute = test.absolutePos(pos);
        var server = NetworkContent.block(DeviceType.ANDESITE_SERVER);
        var router = NetworkContent.block(DeviceType.ANDESITE_ROUTER);
        var access = NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE);
        var topHit = new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false);
        var sideHit = new BlockHitResult(Vec3.atCenterOf(absolute), Direction.EAST, absolute, false);
        for (var block : List.of(server, router)) {
            ItemStack item = block.asItem().getDefaultInstance();
            var placement = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, item, topHit);
            player.setShiftKeyDown(false);
            test.assertTrue(block.getStateForPlacement(placement).getValue(BlockStateProperties.FACING)
                    == player.getDirection().getOpposite(), "Regular placement should face the player");
            var wall = block.getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, item, sideHit));
            test.assertTrue(wall.getValue(MountedDeviceBlock.SHAFT_FACE) == Direction.WEST
                    && wall.getValue(BlockStateProperties.FACING).getAxis() != Direction.Axis.X,
                    "Wall placement should attach the shaft to the clicked face and leave the front clear");
            player.setShiftKeyDown(true);
            test.assertTrue(block.getStateForPlacement(placement).getValue(BlockStateProperties.FACING)
                    == player.getDirection(), "Sneaking placement should face away from the player");
        }
        ItemStack wrench = AllItems.WRENCH.asStack();
        player.setItemInHand(InteractionHand.MAIN_HAND, wrench);
        for (var block : List.of(server, router, access,
                NetworkContent.block(DeviceType.SERVER_STORAGE_BUS), NetworkContent.block(DeviceType.NETWORK_TERMINAL),
                NetworkContent.block(DeviceType.CRAFTING_NETWORK_TERMINAL),
                NetworkContent.block(DeviceType.NETWORK_TICKER), NetworkContent.block(DeviceType.ANDESITE_MECHANICAL_BEACON))) {
            test.setBlock(pos, block);
            var state = level.getBlockState(absolute);
            var entity = level.getBlockEntity(absolute);
            player.setShiftKeyDown(false);
            boolean beacon = block == NetworkContent.block(DeviceType.ANDESITE_MECHANICAL_BEACON);
            var hit = beacon ? topHit : sideHit;
            var use = new UseOnContext(player, InteractionHand.MAIN_HAND, hit);
            test.assertTrue(state.useItemOn(wrench, level, player, InteractionHand.MAIN_HAND, hit)
                    == ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION, "The wrench must reach the item instead of the device menu");
            test.assertTrue(wrench.getItem().useOn(use).consumesAction(), "The Create wrench should rotate the block");
            var rotated = level.getBlockState(absolute);
            var facing = beacon ? BlockStateProperties.HORIZONTAL_FACING : BlockStateProperties.FACING;
            test.assertTrue(rotated.getValue(facing) == state.getValue(facing).getClockWise(hit.getDirection().getAxis())
                    && level.getBlockEntity(absolute) == entity, "Rotation should use the clicked axis and keep the block entity");
            if (block instanceof MountedDeviceBlock mounted) {
                test.assertTrue(mounted.shaftFace(rotated) == Direction.DOWN.getClockWise(hit.getDirection().getAxis()),
                        "The shaft should rotate around the same axis");
            } else if (beacon) {
                test.assertTrue(((PoweredDeviceBlock) block).shaftFace(rotated) == Direction.DOWN,
                        "The beacon shaft should stay on the bottom");
            }
            if (block instanceof ServerBlock serverBlock) {
                for (Direction side : Direction.values()) {
                    var panelHit = new BlockHitResult(Vec3.atCenterOf(absolute), side, absolute, false);
                    test.assertTrue(serverBlock.useWithoutItem(rotated, level, absolute, player, panelHit).consumesAction()
                            == (side == rotated.getValue(facing)), "The server should open only on its rotated front");
                }
            } else if (block instanceof DeviceBlock device && device.type.family == DeviceType.Family.TERMINAL) {
                for (Direction side : Direction.values()) {
                    var panelHit = new BlockHitResult(Vec3.atCenterOf(absolute), side, absolute, false);
                    test.assertTrue(device.useWithoutItem(rotated, level, absolute, player, panelHit).consumesAction()
                            == (side == rotated.getValue(facing).getOpposite()), "The terminal should open only on its rotated front");
                }
            }
            player.setShiftKeyDown(true);
            test.assertTrue(wrench.getItem().useOn(use).consumesAction() && level.getBlockState(absolute).isAir(),
                    "Sneak-wrenching should remove " + block.getDescriptionId());
            test.assertTrue(player.getInventory().countItem(block.asItem()) == 1,
                    "Survival sneak-wrenching should return one " + block.getDescriptionId());
        }
        test.succeed();
    }

    @GameTest(template = "test_area")
    public static void poweredDevicesShareThe128RpmThreshold(GameTestHelper test) {
        BlockPos pos = new BlockPos(4, 2, 4);
        for (DeviceType type : List.of(DeviceType.ANDESITE_SERVER, DeviceType.ANDESITE_ROUTER, DeviceType.ANDESITE_MECHANICAL_BEACON)) {
            test.setBlock(pos, NetworkContent.block(type));
            PoweredNode node = test.getBlockEntity(pos);
            node.setSpeed(127);
            test.assertTrue(!node.online() && node.rate() == 0, "127 RPM must leave the device offline");
            for (float speed : new float[]{128, -128}) {
                node.setSpeed(speed);
                test.assertTrue(node.online() && node.rate() == type.capacity / 2d, "128 RPM in either direction must enable the device");
            }
        }
        test.succeed();
    }

    @GameTest(template = "test_area")
    public static void tickerPlacementBypassesPackagerInteraction(GameTestHelper test) {
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        BlockPos pos = new BlockPos(4, 2, 4);
        BlockPos absolute = test.absolutePos(pos);
        test.setBlock(pos, AllBlocks.PACKAGER.get());
        var ticker = NetworkContent.block(DeviceType.NETWORK_TICKER);
        var hit = new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false);
        player.setItemInHand(InteractionHand.MAIN_HAND, ticker.asItem().getDefaultInstance());
        var event = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.RightClickBlock(player, InteractionHand.MAIN_HAND, absolute, hit));
        test.assertTrue(event.getUseBlock() == TriState.FALSE, "The packager must let the held ticker reach item placement");
        var use = new UseOnContext(player, InteractionHand.MAIN_HAND, hit);
        test.assertTrue(ticker.asItem().useOn(use).consumesAction() && test.getBlockState(pos.above()).is(ticker),
                "The ticker should place above the packager without sneaking");
        test.assertTrue(test.getBlockState(pos.above()).getValue(BlockStateProperties.FACING) == Direction.DOWN,
                "Placing on top of a packager should put the base against its top face");

        BlockPos chest = pos.east(4);
        test.setBlock(chest, Blocks.CHEST);
        BlockPos supportPos = test.absolutePos(chest);
        player.setItemInHand(InteractionHand.MAIN_HAND, ticker.asItem().getDefaultInstance());
        var chestHit = new BlockHitResult(Vec3.atCenterOf(supportPos), Direction.EAST, supportPos, false);
        var chestEvent = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.RightClickBlock(player, InteractionHand.MAIN_HAND, supportPos, chestHit));
        test.assertTrue(chestEvent.getUseBlock() == TriState.FALSE, "A held ticker should place against a chest without opening it");
        for (Direction surface : Direction.values()) {
            var surfaceHit = new BlockHitResult(Vec3.atCenterOf(supportPos).relative(surface, 0.5), surface, supportPos, false);
            var placement = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, ticker.asItem().getDefaultInstance(), surfaceHit);
            var placed = ticker.getStateForPlacement(placement);
            Direction base = surface.getOpposite();
            test.assertTrue(placed != null && placed.getValue(BlockStateProperties.FACING) == base,
                    "The base must face the clicked surface for " + surface);
            var shape = placed.getShape(test.getLevel(), supportPos.relative(surface));
            test.assertTrue(base.getAxisDirection() == Direction.AxisDirection.NEGATIVE
                            ? shape.min(base.getAxis()) == 0 && shape.max(base.getAxis()) == 0.5
                            : shape.min(base.getAxis()) == 0.5 && shape.max(base.getAxis()) == 1,
                    "The half block must touch its support for " + surface);
        }
        test.succeed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void tickerRightClickKeepsRouterRangeWhenMountedAgainstABarrel(GameTestHelper test) {
        var level = test.getLevel();
        var world = NetworkWorld.get(level);
        var router = powered(test, new BlockPos(5, 2, 5), DeviceType.COPPER_ROUTER);
        var barrelPos = new BlockPos(9, 2, 5);
        test.setBlock(barrelPos, Blocks.BARREL);
        var ticker = NetworkContent.block(DeviceType.NETWORK_TICKER);
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(world.node(router.id()) != null && world.node(router.id()).online(),
                "The router must be online before binding and placing the ticker"))
                .thenExecute(() -> {
                    var stack = ticker.asItem().getDefaultInstance();
                    player.setItemInHand(InteractionHand.MAIN_HAND, stack);
                    var routerHit = new BlockHitResult(Vec3.atCenterOf(router.pos()), Direction.EAST, router.pos(), false);
                    test.assertTrue(ticker.asItem().onItemUseFirst(stack, new UseOnContext(player, InteractionHand.MAIN_HAND, routerHit))
                                    .consumesAction() && router.id().equals(RouterItem.binding(stack)),
                            "Right-clicking the router with the ticker must bind that router");
                    var preview = RouterItem.rememberedPreview(stack, router.id());
                    test.assertTrue(preview != null && preview.width() == router.type().range && !preview.beacon(),
                            "The bound ticker must retain the complete router coverage for the placement preview");
                    var barrel = test.absolutePos(barrelPos);
                    var barrelHit = new BlockHitResult(Vec3.atCenterOf(barrel).relative(Direction.EAST, 0.5), Direction.EAST, barrel, false);
                    var event = NeoForge.EVENT_BUS.post(new PlayerInteractEvent.RightClickBlock(player, InteractionHand.MAIN_HAND, barrel, barrelHit));
                    test.assertTrue(event.getUseBlock() == TriState.FALSE
                                    && ticker.asItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, barrelHit)).consumesAction(),
                            "The held ticker must mount on the barrel face without opening the inventory");
                    PassiveNode mounted = test.getBlockEntity(barrelPos.east());
                    test.assertTrue(mounted.facing() == Direction.WEST && router.id().equals(mounted.settings().router),
                            "The bottom must face the barrel and placement in range must keep the router binding");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void beaconReachabilityRespectsDirection(GameTestHelper test) {
        PoweredNode andesite = powered(test, new BlockPos(1, 2, 3), DeviceType.ANDESITE_MECHANICAL_BEACON);
        PoweredNode copper = powered(test, new BlockPos(20, 2, 3), DeviceType.COPPER_MECHANICAL_BEACON);
        test.succeedWhen(() -> {
            test.assertTrue(andesite.online() && copper.online(), "128 RPM enables both beacons");
            var world = NetworkWorld.get(test.getLevel());
            test.assertTrue(Routes.beaconReachable(world, copper, false).contains(andesite.id()), "Copper should send to andesite");
            test.assertTrue(!Routes.beaconReachable(world, andesite, false).contains(copper.id()), "The reverse edge is outside andesite coverage");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 160)
    public static void tickersSendAndInterceptNativePackagesBetweenContainers(GameTestHelper test) {
        powered(test, new BlockPos(8, 2, 3), DeviceType.ANDESITE_ROUTER);
        BlockPos sourcePos = new BlockPos(7, 2, 5);
        BlockPos receiverPos = new BlockPos(11, 2, 5);
        var type = NetworkContent.block(DeviceType.NETWORK_TICKER);
        test.setBlock(sourcePos, type);
        test.setBlock(receiverPos, type);
        test.setBlock(sourcePos.below(), Blocks.CHEST);
        test.setBlock(sourcePos.west(), Blocks.CHEST);
        test.setBlock(receiverPos.east(), Blocks.CHEST);
        PassiveNode source = test.getBlockEntity(sourcePos);
        PassiveNode receiver = test.getBlockEntity(receiverPos);
        ChestBlockEntity outgoing = test.getBlockEntity(sourcePos.below());
        ChestBlockEntity ignoredSide = test.getBlockEntity(sourcePos.west());
        ChestBlockEntity incoming = test.getBlockEntity(receiverPos.east());
        source.configureTicker("Source", false);
        receiver.configureTicker("Old destination", false);
        test.assertTrue(receiver.tickerAddress().matchesAddress("Old destination"), "The saved exact address must match");
        receiver.configureTicker("Region-(north|west)-[0-9]+", true);
        test.assertTrue(!receiver.tickerAddress().matchesAddress("Old destination")
                && receiver.tickerAddress().matchesAddress("Region-west-42"), "Renaming must replace the filter");
        test.assertTrue(!receiver.tickerAddress().matchesAddress("other Region-west-42"), "Regex must match the full address");
        test.assertTrue(receiver.tickerInventory().getSlots() == 18, "The buffer should match the native Frogport");
        ItemStack own = PackageItem.containing(List.of(new ItemStack(Items.IRON_INGOT)));
        PackageItem.addAddress(own, "Source");
        ItemStack sending = PackageItem.containing(List.of(new ItemStack(Items.COPPER_INGOT, 13)));
        PackageItem.addAddress(sending, "Region-west-42");
        outgoing.setItem(0, own);
        outgoing.setItem(1, sending.copy());
        outgoing.setItem(2, new ItemStack(Items.GOLD_INGOT));
        ItemStack noDestination = sending.copy();
        PackageItem.addAddress(noDestination, "Unreachable-test-destination");
        outgoing.setItem(3, noDestination);
        ignoredSide.setItem(0, sending.copy());
        test.succeedWhen(() -> {
            test.assertTrue(outgoing.getItem(1).isEmpty(), "The outgoing package should be taken from its chest");
            test.assertTrue(PackageItem.getAddress(outgoing.getItem(0)).equals("Source"), "A matching package must stay local");
            test.assertTrue(outgoing.getItem(2).is(Items.GOLD_INGOT), "A loose item must stay in the chest");
            test.assertTrue(ItemStack.matches(outgoing.getItem(3), noDestination), "An unrouteable package must stay in the attached chest");
            test.assertTrue(ItemStack.matches(ignoredSide.getItem(0), sending), "A package against a side other than the base must stay in place");
            test.assertTrue(PackageItem.isPackage(incoming.getItem(0))
                    && PackageItem.getAddress(incoming.getItem(0)).equals("Region-west-42"),
                    "The matching package should be intercepted and pushed to the receiving chest");
            test.assertTrue(source.settings().router == null && source.settings().destination == null
                    && receiver.settings().router == null, "Automatic routing should work without a saved binding");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 120)
    public static void wallMountedTickerCollectsFromAttachedPackager(GameTestHelper test) {
        powered(test, new BlockPos(8, 2, 3), DeviceType.ANDESITE_ROUTER);
        BlockPos sourcePos = new BlockPos(7, 2, 5);
        BlockPos packagerPos = sourcePos.west();
        BlockPos receiverPos = new BlockPos(11, 2, 5);
        var type = NetworkContent.block(DeviceType.NETWORK_TICKER);
        test.setBlock(packagerPos.south(), Blocks.CHEST);
        test.setBlock(packagerPos, AllBlocks.PACKAGER.getDefaultState().setValue(PackagerBlock.FACING, Direction.NORTH));
        test.setBlock(sourcePos, type.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.WEST));
        test.setBlock(receiverPos, type);
        PassiveNode receiver = test.getBlockEntity(receiverPos);
        receiver.configureTicker("Wall-packager-test", false);
        PackagerBlockEntity packager = test.getBlockEntity(packagerPos);
        ItemStack sealed = PackageItem.containing(List.of(new ItemStack(Items.COPPER_INGOT, 13)));
        PackageItem.addAddress(sealed, "Wall-packager-test");
        packager.inventory.setStackInSlot(0, sealed.copy());
        test.succeedWhen(() -> {
            test.assertTrue(packager.heldBox.isEmpty(), "The ticker should collect the output from the packager against its base");
            test.assertTrue(ItemStack.matches(receiver.tickerInventory().getStackInSlot(0), sealed),
                    "The recipient should get the same sealed parcel from the wall-mounted ticker");
        });
    }

    @GameTest(template = "test_area", timeoutTicks = 80)
    public static void routerReservesPackagesAndForwardsOnePerTick(GameTestHelper test) {
        PoweredNode router = powered(test, new BlockPos(8, 2, 3), DeviceType.ANDESITE_ROUTER);
        BlockPos sourcePos = new BlockPos(7, 2, 5);
        BlockPos receiverPos = new BlockPos(11, 2, 5);
        var type = NetworkContent.block(DeviceType.NETWORK_TICKER);
        test.setBlock(sourcePos, type);
        test.setBlock(receiverPos, type);
        PassiveNode source = test.getBlockEntity(sourcePos);
        PassiveNode receiver = test.getBlockEntity(receiverPos);
        source.configureTicker("Source", false);
        receiver.configureTicker("Receiver", false);
        ItemStack box = PackageItem.containing(List.of(new ItemStack(Items.COPPER_INGOT, 64)));
        PackageItem.addAddress(box, "Receiver");
        test.startSequence().thenIdle(12).thenExecute(() -> {
            var world = NetworkWorld.get(test.getLevel());
            test.assertTrue(Routes.tickerRouters(world, source).stream().anyMatch(node -> node.id().equals(router.id())),
                    "An unbound ticker should find its covering router");
            source.settings().router = UUID.randomUUID();
            test.assertTrue(TickerPackages.dispatch(source, box, true) != TickerPackages.Dispatch.SENT,
                    "An unavailable manually bound router should pause sending");
            source.settings().router = router.id();
            test.assertTrue(Routes.tickerRouters(world, source).stream().map(NetworkNode::id).toList().equals(List.of(router.id())),
                    "The saved binding should select an exclusive router");
            for (int i = 0; i < router.type().capacity; i++) {
                test.assertTrue(TickerPackages.dispatch(source, box, false) == TickerPackages.Dispatch.SENT, "A free router slot should admit a package");
            }
            test.assertTrue(TickerPackages.dispatch(source, box, true) != TickerPackages.Dispatch.SENT, "The sending ticker must refuse a full route");
            var buffered = world.transfers.routerBuffer(router);
            test.assertTrue(buffered.size() == router.type().capacity, "All locally arrived packages should be visible");
            test.assertTrue(PackageItem.isPackage(world.transfers.takeFromRouter(router, buffered.getFirst().id(), 1)),
                    "A full router should allow manual extraction of a real package");
            test.assertTrue(TickerPackages.dispatch(source, box, false) == TickerPackages.Dispatch.SENT, "Extraction should reopen capacity");
            long now = test.getLevel().getServer().overworld().getGameTime();
            world.transfers.tick(test.getLevel(), now);
            world.transfers.tick(test.getLevel(), now);
            test.assertTrue(receiver.tickerInventory().getStackInSlot(0).isEmpty(),
                    "A parcel should not complete two half-speed steps on the same tick");
            world.transfers.tick(test.getLevel(), now + 1);
            world.transfers.tick(test.getLevel(), now + 1);
            test.assertTrue(PackageItem.isPackage(receiver.tickerInventory().getStackInSlot(0))
                    && receiver.tickerInventory().getStackInSlot(1).isEmpty(), "Only one whole package should leave the router per tick");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 180)
    public static void nativeStockTickerReadsStorageServerThroughPackager(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos serverPos = new BlockPos(5, 2, 4);
        PoweredNode server = storage(test, serverPos, DeviceType.ANDESITE_SERVER, 23);
        ChestBlockEntity chest = test.getBlockEntity(serverPos.east(3));
        chest.setItem(1, new ItemStack(Items.DIRT, 7));
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        BlockPos absolute = test.absolutePos(serverPos);
        BlockPos packagerPos = serverPos.south();
        var hit = new BlockHitResult(Vec3.atCenterOf(absolute).relative(Direction.SOUTH, 0.5),
                Direction.SOUTH, absolute, false);
        var placement = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, AllBlocks.PACKAGER.asStack(), hit);
        var packagerState = AllBlocks.PACKAGER.get().getStateForPlacement(placement);
        test.assertTrue(packagerState != null && packagerState.getValue(PackagerBlock.FACING) == Direction.SOUTH,
                "The native packager should use the server as the backing inventory");
        test.setBlock(packagerPos, packagerState);
        PackagerBlockEntity packager = test.getBlockEntity(packagerPos);
        BlockPos linkPos = packagerPos.above();
        test.setBlock(linkPos, AllBlocks.STOCK_LINK.getDefaultState()
                .setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        PackagerLinkBlockEntity link = test.getBlockEntity(linkPos);
        BlockPos tickerPos = serverPos.south(4);
        test.setBlock(tickerPos, AllBlocks.STOCK_TICKER.get());
        StockTickerBlockEntity ticker = test.getBlockEntity(tickerPos);
        ticker.behaviour.freqId = link.behaviour.freqId;
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        ItemStack dirt = new ItemStack(Items.DIRT);
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(link.getPackager() == packager, "The stock link must see the attached packager");
            test.assertTrue(ticker.getAccurateSummary().getCountOf(iron) == 23
                    && ticker.getAccurateSummary().getCountOf(dirt) == 7,
                    "The native ticker must display the contents of the server's attached chest");
        }).thenExecute(() -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, iron.copy());
            clickFilter(player, test.absolutePos(serverPos.east()), Direction.EAST);
            var inventory = packager.targetInventory.getInventory();
            test.assertTrue(inventory.extractItem(0, 1, true).is(Items.IRON_INGOT)
                    && inventory.extractItem(1, 1, false).isEmpty(),
                    "Both simulated and real extraction must respect the storage filter");
            test.assertTrue(chest.getItem(0).getCount() == 23 && chest.getItem(1).getCount() == 7,
                    "Viewing or simulating must leave physical stock untouched");
            test.assertTrue(level.getCapability(Capabilities.ItemHandler.BLOCK, server.pos(), Direction.NORTH) == null,
                    "The server panel must not turn into an inventory port");
        }).thenWaitUntil(() -> {
            var summary = ticker.getAccurateSummary();
            test.assertTrue(summary.getCountOf(iron) == 23 && summary.getCountOf(dirt) == 0,
                    "The native ticker must hide items rejected by the server filter");
        }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 180)
    public static void nativeFactoryGaugeCapsFiniteDisplayAndStillShowsInfinity(GameTestHelper test) {
        BlockPos serverPos = new BlockPos(5, 2, 4);
        powered(test, serverPos, DeviceType.BEACON_SERVER);
        var drivePos = serverPos.east();
        test.setBlock(drivePos, NetworkContent.STORAGE_DRIVE.get());
        StorageDrive drive = test.getBlockEntity(drivePos);
        var iron = new ItemStack(Items.IRON_INGOT);
        int stackSize = iron.getMaxStackSize();
        drive.bind(iron, FluidStack.EMPTY);
        drive.store(99 * stackSize);

        var packagerPos = serverPos.south();
        test.setBlock(packagerPos, AllBlocks.PACKAGER.getDefaultState().setValue(PackagerBlock.FACING, Direction.SOUTH));
        PackagerBlockEntity packager = test.getBlockEntity(packagerPos);
        var linkPos = packagerPos.above();
        test.setBlock(linkPos, AllBlocks.STOCK_LINK.getDefaultState()
                .setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        PackagerLinkBlockEntity link = test.getBlockEntity(linkPos);
        var gaugePos = serverPos.south(4);
        test.setBlock(gaugePos, AllBlocks.FACTORY_GAUGE.get());
        FactoryPanelBlockEntity gauge = test.getBlockEntity(gaugePos);
        var panel = gauge.panels.get(PanelSlot.BOTTOM_RIGHT);
        panel.setNetwork(link.behaviour.freqId);
        panel.setFilter(iron);
        panel.enable();
        panel.upTo = false;
        test.startSequence().thenWaitUntil(() -> test.assertTrue(panel.getLevelInStorage() == 99 * stackSize,
                "The actual factory gauge must read the drive through the server, packager and stock link"))
                .thenExecute(() -> {
                    int max = panel.createBoard(test.makeMockPlayer(GameType.SURVIVAL), null).maxValue();
                    test.assertTrue(max == 100 && panel.getCountLabelForValueBox().getString().equals("99▤"),
                            "Create's target ceiling must be 100 and smaller stock must keep its exact stack reading");
                    drive.store(80 * stackSize);
                    packager.invalidate();
                    LogisticsManager.SUMMARIES.invalidate(panel.network);
                    test.assertTrue(panel.getLevelInStorage() == 179 * stackSize
                                    && panel.getCountLabelForValueBox().getString().equals("100▤"),
                            "Only the visible stock should stop at 100 stacks");
                    panel.upTo = true;
                    test.assertTrue(panel.getCountLabelForValueBox().getString().equals("100"),
                            "The gauge should preserve the original item mode and its unit");
                    drive.store(drive.room());
                    packager.invalidate();
                    LogisticsManager.SUMMARIES.invalidate(panel.network);
                    panel.upTo = false;
                    test.assertTrue(panel.getLevelInStorage() >= BigItemStack.INF
                                    && panel.getCountLabelForValueBox().getString().trim().equals("∞"),
                            "Unlimited storage must keep Create's infinity symbol");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 180)
    public static void fluidLogisticsTankChargesThenSuppliesTheAttachedFluidPackager(GameTestHelper test) throws ReflectiveOperationException {
        var infiniteTank = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("fluidlogistics", "infinite_fluid_tank"));
        var fluidPackager = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("fluidlogistics", "fluid_packager"));
        if (infiniteTank.isEmpty() || fluidPackager.isEmpty()) {
            test.succeed();
            return;
        }
        var level = test.getLevel();
        var serverPos = new BlockPos(5, 2, 4);
        PoweredNode server = powered(test, serverPos, DeviceType.COPPER_SERVER);
        test.setBlock(serverPos.east(), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS));
        var tankPos = serverPos.east(2);
        test.setBlock(tankPos, infiniteTank.get());
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var hit = new BlockHitResult(Vec3.atCenterOf(server.pos()).relative(Direction.SOUTH, 0.5), Direction.SOUTH, server.pos(), false);
        var placement = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, fluidPackager.get().asItem().getDefaultInstance(), hit);
        var packagerState = fluidPackager.get().getStateForPlacement(placement);
        test.assertTrue(packagerState != null && packagerState.getValue(PackagerBlock.FACING) == Direction.SOUTH,
                "Fluid Logistics must recognize the copper server as the actual backing block at placement");
        var packagerPos = serverPos.south();
        test.setBlock(packagerPos, packagerState);
        var packager = test.getBlockEntity(packagerPos);
        var target = (TankManipulationBehaviour) packager.getClass().getField("fluidTarget").get(packager);
        var storage = NetworkWorld.get(level).storage;
        var tank = level.getCapability(Capabilities.FluidHandler.BLOCK, test.absolutePos(tankPos), Direction.WEST);
        test.assertTrue(tank != null && tank.getTankCapacity(0) > 1, "The addon's configurable tank must expose a fluid capacity");
        int capacity = tank.getTankCapacity(0);
        var water = new FluidStack(Fluids.WATER, 1000);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(server.online() && target.getInventory() instanceof StorageFluidAccess,
                "The actual fluid packager must find the server's optional network fluid capability"))
                .thenExecute(() -> {
                    var port = target.getInventory();
                    var charge = water.copyWithAmount(capacity - 1);
                    test.assertTrue(port.fill(charge, FluidAction.SIMULATE) == capacity - 1 && tank.getFluidInTank(0).isEmpty()
                                    && port.fill(charge, FluidAction.EXECUTE) == capacity - 1 && port.getTanks() == 0
                                    && port.drain(water, FluidAction.EXECUTE).isEmpty()
                                    && storage.capacity(server).fluids().used() == capacity - 1L,
                            "Priming liquid is physically stored and visible in capacity, but must not be offered for extraction");
                    var priming = storage.fluids(server).getFirst();
                    test.assertTrue(priming.count() == 0 && !priming.infinite() && priming.priming() == capacity - 1L,
                            "The terminal stock must show the locked liquid separately from withdrawable stock");
                    storage.organize(server, player.getUUID());
                    test.assertTrue(tank.getFluidInTank(0).getAmount() == capacity - 1,
                            "Storage organization must not move or lose any priming fluid");
                    test.assertTrue(port.fill(water, FluidAction.SIMULATE) == 1 && port.fill(water, FluidAction.EXECUTE) == 1
                                    && port.getTanks() == 1 && port.getFluidInTank(0).getAmount() == BigItemStack.INF,
                            "The addon's final millibucket must switch the packager's stock view to unlimited");
                    server.settings().infiniteFluidLimit = 1500;
                    var request = water.copyWithAmount(2500);
                    test.assertTrue(port.drain(request, FluidAction.SIMULATE).getAmount() == 1500
                                    && port.drain(request, FluidAction.EXECUTE).getAmount() == 1500
                                    && port.drain(request, FluidAction.EXECUTE).getAmount() == 1500
                                    && tank.getFluidInTank(0).getAmount() == capacity,
                            "The full tank should supply repeatedly through the native packager port within the server limit");
                    test.assertTrue(port.fill(water, FluidAction.SIMULATE) == 1000 && port.fill(water, FluidAction.EXECUTE) == 1000
                                    && port.drain(new FluidStack(Fluids.LAVA, 1000), FluidAction.EXECUTE).isEmpty(),
                            "The server should void only matching fluid once the tank supplies it infinitely");
                    var fallbackPos = serverPos.east().north();
                    test.setBlock(fallbackPos, AllBlocks.FLUID_TANK.get());
                    FluidTankBlockEntity fallback = test.getBlockEntity(fallbackPos);
                    NetworkWorld.get(level).invalidateStorage();
                    test.assertTrue(port.fill(water, FluidAction.EXECUTE) == 1000
                                    && fallback.getTankInventory().isEmpty()
                                    && tank.getFluidInTank(0).getAmount() == capacity,
                            "An infinite fluid must not reach a regular tank when it is deposited");
                }).thenSucceed();
    }

    @GameTest(template = "test_area", timeoutTicks = 160)
    public static void remoteRecipeIngredientsArriveInTheSavedGrid(GameTestHelper test) {
        BlockPos pos = new BlockPos(2, 2, 3);
        PoweredNode server = storage(test, pos, DeviceType.ANDESITE_SERVER, 0);
        ChestBlockEntity chest = test.getBlockEntity(pos.east(3));
        chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 2));
        PoweredNode router = powered(test, new BlockPos(8, 2, 3), DeviceType.ANDESITE_ROUTER);
        server.settings().router = router.id();
        BlockPos terminalPos = new BlockPos(8, 2, 4);
        test.setBlock(terminalPos, NetworkContent.block(DeviceType.CRAFTING_NETWORK_TERMINAL));
        PassiveNode terminal = test.getBlockEntity(terminalPos);
        ServerPlayer player = new ServerPlayer(test.getLevel().getServer(), test.getLevel(),
                new GameProfile(UUID.randomUUID(), "logistics-test"), ClientInformation.createDefault()) {
            @Override
            public int awardRecipes(java.util.Collection<net.minecraft.world.item.crafting.RecipeHolder<?>> recipes) {
                return recipes.size();
            }
        };
        var world = NetworkWorld.get(test.getLevel());
        var draft = world.draft(terminal.id(), player.getUUID());
        ResourceLocation id = ResourceLocation.withDefaultNamespace("stick");
        CraftingRecipe recipe = (CraftingRecipe) test.getLevel().getRecipeManager().byKey(id).orElseThrow().value();
        test.runAfterDelay(12, () -> {
            var changes = CraftingPlanner.plan(recipe, draft, player, world.storage.stock(server));
            test.assertTrue(changes != null && changes.size() == 2, "The stick recipe should require two available planks");
            var source = Transfers.Endpoint.node(server);
            var target = Transfers.Endpoint.player(player, router, terminal);
            var route = world.transfers.route(source, target, test.getLevel());
            test.assertTrue(route.size() == 1 && route.getFirst().id().equals(router.id()), "The router should be the only buffered hop");
            for (var change : changes) {
                var held = world.storage.takeItems(server, change.sample(), 1, false);
                world.transfers.fillDraft(source, target, terminal.id(), change.index(), held, route, test.getLevel());
            }
            test.assertTrue(draft.isEmpty(), "Pending remote ingredients must not appear as usable items");
        });
        test.succeedWhen(() -> {
            test.assertTrue(draft.getItems().stream().mapToInt(ItemStack::getCount).sum() == 2, "Both actual planks should reach the saved grid");
            test.assertTrue(world.storage.stock(server).isEmpty(), "The planks must have been removed from the source");
            int crafted = CraftingPlanner.finishBatch(player, draft, id, 3200);
            test.assertTrue(crafted == 4 && draft.isEmpty() && player.getInventory().countItem(Items.STICK) == 4,
                    "A large transfer allowance must still craft only what the delivered ingredients can make");
        });
    }

    private static PoweredNode storage(GameTestHelper test, BlockPos pos, DeviceType type, int amount) {
        PoweredNode server = powered(test, pos, type);
        test.setBlock(pos.east(), NetworkContent.block(DeviceType.SERVER_ACCESS_INTERFACE).defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.WEST));
        test.setBlock(pos.east(2), NetworkContent.block(DeviceType.SERVER_STORAGE_BUS).defaultBlockState()
                .setValue(BlockStateProperties.FACING, Direction.EAST));
        test.setBlock(pos.east(3), Blocks.CHEST);
        ChestBlockEntity chest = test.getBlockEntity(pos.east(3));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, amount));
        return server;
    }

    private static PoweredNode powered(GameTestHelper test, BlockPos pos, DeviceType type) {
        test.setBlock(pos, NetworkContent.block(type));
        test.setBlock(pos.below(), AllBlocks.CREATIVE_MOTOR.getDefaultState().setValue(BlockStateProperties.FACING, Direction.UP));
        CreativeMotorBlockEntity motor = test.getBlockEntity(pos.below());
        motor.generatedSpeed.setValue(128);
        return test.getBlockEntity(pos);
    }
}
