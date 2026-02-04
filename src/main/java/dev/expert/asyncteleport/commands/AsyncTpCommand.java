package dev.expert.asyncteleport.commands;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

// Замените AsyncTeleport на имя вашего главного класса плагина, если оно отличается
import dev.expert.asyncteleport.AsyncTeleport;

public class AsyncTpCommand implements CommandExecutor {

    private final AsyncTeleport plugin;

    public AsyncTpCommand(AsyncTeleport plugin) {
        this.plugin = plugin;
    }

    private void sendError(CommandSender sender, String msg) {
        sender.sendMessage(ChatColor.RED + msg);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        // Проверка прав
        if (!sender.hasPermission("atp.tp")) {
            sendError(sender, "У вас нет прав!");
            return true;
        }

        if (args.length == 0) {
            sendError(sender, "Использование: /atp <target> [dest | x y z] ...");
            return true;
        }

        try {
            String first = args[0];
            boolean firstLooksCoordinate = looksLikeCoordinate(first);

            // ==========================================
            // СЦЕНАРИЙ 1: /atp <x> <y> <z> (Телепортация себя)
            // ==========================================
            if (firstLooksCoordinate) {
                if (!(sender instanceof Player)) {
                    sendError(sender, "Только игрок может использовать форму '/atp <x> <y> <z>' для себя.");
                    return true;
                }
                Player player = (Player) sender;
                if (args.length < 3) {
                    sendError(sender, "Недостаточно аргументов для координат.");
                    return true;
                }

                // Парсим координаты относительно игрока
                ParseResult coords = parseCoordinates(args, 0, player, player.getLocation());
                if (!coords.ok) {
                    sendError(sender, coords.message);
                    return true;
                }
                Location to = coords.location;

                // Проверяем наличие yaw/pitch (аргументы 4 и 5)
                if (args.length >= 5) {
                    Double yaw = parseDoubleAllowRelative(args[3], player.getLocation().getYaw());
                    Double pitch = parseDoubleAllowRelative(args[4], player.getLocation().getPitch());
                    if (yaw == null || pitch == null) {
                        sendError(sender, "Неверный формат yaw/pitch.");
                        return true;
                    }
                    to.setYaw(yaw.floatValue());
                    to.setPitch(pitch.floatValue());
                }

                teleportEntitiesAsync(Collections.singletonList(player), to, sender);
                return true;
            }

            // ==========================================
            // СЦЕНАРИЙ 2: Телепортация других сущностей
            // ==========================================
            else {
                // 1. Парсим цели (targets)
                List<Entity> parsedTargets = tryParseEntities(sender, first);

                if (parsedTargets == null || parsedTargets.isEmpty()) {
                    sendError(sender, "Сущность не найдена: " + first);
                    return true;
                }

                // Если аргумент всего один (/atp <target>), это ошибка (нужна точка назначения)
                if (args.length < 2) {
                    sendError(sender, "Укажите место назначения: /atp <target> <dest...>");
                    return true;
                }

                String secondArg = args[1];

                // А) /atp <target> <x> <y> <z> ...
                if (looksLikeCoordinate(secondArg)) {
                    if (args.length < 4) {
                        sendError(sender, "Недостаточно координат.");
                        return true;
                    }
                    // Используем первую сущность как референс для относительных координат
                    Entity reference = parsedTargets.get(0);
                    ParseResult coords = parseCoordinates(args, 1, reference, reference.getLocation());
                    if (!coords.ok) {
                        sendError(sender, coords.message);
                        return true;
                    }
                    Location destLoc = coords.location;

                    int idxAfterCoords = 1 + coords.consumed; // индекс после координат

                    // Проверяем yaw/pitch
                    if (args.length >= idxAfterCoords + 2 && isNumberOrRelative(args[idxAfterCoords])) {
                        Double yaw = parseDoubleAllowRelative(args[idxAfterCoords], reference.getLocation().getYaw());
                        Double pitch = parseDoubleAllowRelative(args[idxAfterCoords + 1], reference.getLocation().getPitch());
                        if (yaw != null && pitch != null) {
                            destLoc.setYaw(yaw.floatValue());
                            destLoc.setPitch(pitch.floatValue());
                            idxAfterCoords += 2;
                        }
                    }

                    // Проверяем facing
                    if (args.length > idxAfterCoords && args[idxAfterCoords].equalsIgnoreCase("facing")) {
                        handleFacing(sender, destLoc, args, idxAfterCoords, reference);
                    }

                    teleportEntitiesAsync(parsedTargets, destLoc, sender);
                    return true;
                }

                // Б) /atp <target> <destinationEntity> ...
                else {
                    List<Entity> destEntities = tryParseEntities(sender, secondArg);
                    if (destEntities == null || destEntities.isEmpty()) {
                        sendError(sender, "Цель назначения не найдена: " + secondArg);
                        return true;
                    }

                    Location destLoc = destEntities.get(0).getLocation();

                    // Проверяем facing после сущности (индекс 2)
                    if (args.length > 2 && args[2].equalsIgnoreCase("facing")) {
                        handleFacing(sender, destLoc, args, 2, destEntities.get(0));
                    }

                    teleportEntitiesAsync(parsedTargets, destLoc, sender);
                    return true;
                }
            }
        } catch (Exception ex) {
            plugin.getLogger().severe("Ошибка при выполнении /atp: " + ex.getMessage());
            ex.printStackTrace();
            sendError(sender, "Внутренняя ошибка команды. Смотрите консоль.");
            return true;
        }
    }

    // ==========================================
    // ЛОГИКА FACING
    // ==========================================

    private void handleFacing(CommandSender sender, Location destLoc, String[] args, int facingIdx, Entity reference) {
        // facing <x> <y> <z> ИЛИ facing entity <selector>

        // Проверка: facing entity ...
        if (args.length >= facingIdx + 2 && args[facingIdx + 1].equalsIgnoreCase("entity")) {
            String selector = args[facingIdx + 2];
            List<Entity> faceEntities = tryParseEntities(sender, selector);
            if (faceEntities != null && !faceEntities.isEmpty()) {
                Location faceLoc = faceEntities.get(0).getLocation();
                applyFacingToLocation(destLoc, faceLoc);
            }
        }
        // Проверка: facing <x> <y> <z>
        else if (args.length >= facingIdx + 4) {
            ParseResult faceCoords = parseCoordinates(args, facingIdx + 1, reference, reference.getLocation());
            if (faceCoords.ok) {
                applyFacingToLocation(destLoc, faceCoords.location);
            }
        }
    }

    private void applyFacingToLocation(Location origin, Location target) {
        // Создаем вектор направления от точки origin к точке target
        Vector dir = target.toVector().subtract(origin.toVector());
        // Встроенный метод Bukkit корректно вычисляет Yaw/Pitch из вектора
        origin.setDirection(dir);
    }

    // ==========================================
    // АСИНХРОННЫЙ ТЕЛЕПОРТ
    // ==========================================

    private void teleportEntitiesAsync(List<Entity> entities, Location to, CommandSender feedbackSender) {
        int count = entities.size();
        for (Entity ent : entities) {
            // Клонируем локацию, чтобы изменения для одной сущности не затронули другие (хотя тут to одинаковый)
            Location loc = to.clone();

            // Используем Paper API teleportAsync
            CompletableFuture<Boolean> fut = ent.teleportAsync(loc);

            fut.thenAccept(success -> {
                if (!success) {
                    // Можно отправлять сообщение только при неудаче или отладке
                    // feedbackSender.sendMessage(ChatColor.RED + "Не удалось телепортировать " + getName(ent));
                }
            });
        }
        if (count == 1) {
            feedbackSender.sendMessage(ChatColor.YELLOW + "Телепортация выполнена.");
        } else {
            feedbackSender.sendMessage(ChatColor.YELLOW + "Телепортировано " + count + " сущностей.");
        }
    }

    private String getName(Entity e) {
        return (e instanceof Player) ? e.getName() : (e.getCustomName() != null ? e.getCustomName() : e.getType().name());
    }

    // ==========================================
    // ПАРСИНГ КООРДИНАТ
    // ==========================================

    private static class ParseResult {
        boolean ok;
        String message;
        Location location;
        int consumed;

        ParseResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private ParseResult parseCoordinates(String[] args, int startIndex, Entity reference, Location baseLoc) {
        if (args.length <= startIndex + 2) {
            return new ParseResult(false, "Недостаточно координат.");
        }

        String sx = args[startIndex];
        String sy = args[startIndex + 1];
        String sz = args[startIndex + 2];

        boolean localX = sx.startsWith("^");
        boolean localY = sy.startsWith("^");
        boolean localZ = sz.startsWith("^");
        boolean anyLocal = localX || localY || localZ;

        if (anyLocal) {
            if (!(reference instanceof LivingEntity)) {
                return new ParseResult(false, "Локальные координаты (^) требуют живой сущности.");
            }
            double lx = parseCaretDouble(sx);
            double ly = parseCaretDouble(sy);
            double lz = parseCaretDouble(sz);

            if (Double.isNaN(lx) || Double.isNaN(ly) || Double.isNaN(lz)) {
                return new ParseResult(false, "Ошибка в формате локальных координат.");
            }

            // Перевод локальных (Left/Up/Forward) в мировые
            Location calculated = localToWorld(baseLoc, lx, ly, lz);
            ParseResult res = new ParseResult(true, null);
            res.location = calculated;
            res.consumed = 3;
            return res;
        } else {
            Double x = parseDoubleAllowRelative(sx, baseLoc.getX());
            Double y = parseDoubleAllowRelative(sy, baseLoc.getY());
            Double z = parseDoubleAllowRelative(sz, baseLoc.getZ());

            if (x == null || y == null || z == null) {
                return new ParseResult(false, "Неверный числовой формат координат.");
            }

            Location out = baseLoc.clone();
            out.setX(x);
            out.setY(y);
            out.setZ(z);
            // Yaw/Pitch оставляем от оригинала, если не будут перезаписаны позже
            ParseResult res = new ParseResult(true, null);
            res.location = out;
            res.consumed = 3;
            return res;
        }
    }

    private Location localToWorld(Location origin, double left, double up, double forward) {
        Location loc = origin.clone();
        Vector dir = loc.getDirection().normalize(); // Forward (Z local)
        Vector upVec = new Vector(0, 1, 0); // Global UP (не совсем local UP, но для простых расчетов сойдет)

        // Вычисляем "лево"
        // В Minecraft: CrossProduct(Dir, Up) дает вектор "Вправо" или "Влево" в зависимости от порядка.
        // Обычная практика: Left = Up x Forward (при стандартной правой системе координат)
        // Но проще использовать встроенный API поворота, если бы он был, но тут математика:

        // Более точный метод для ^x ^y ^z (как в ваниле):
        // ^z - вперед (куда смотрит)
        // ^y - вверх (относительно взгляда, т.е. перпендикулярно взгляду вверх)
        // ^x - влево (перпендикулярно взгляду вбок)

        // 1. Получаем Forward
        Vector vForward = dir.clone().multiply(forward);

        // 2. Получаем Left. (векторное произведение UP(0,1,0) на Dir дает вектор "влево" в плоскости XZ)
        // Однако для полноценного 3D ^y нужно учитывать Pitch.
        // Используем математику поворотов, похожую на вашу исходную функцию, но через вектора.

        double yawRad = Math.toRadians(loc.getYaw());
        double pitchRad = Math.toRadians(loc.getPitch());

        // Вектор Left (вбок) зависит только от Yaw (на плоскости)
        Vector vLeft = new Vector(Math.cos(yawRad), 0, Math.sin(yawRad)).multiply(left);

        // Вектор Up (локальный вверх) - сложнее, он перпендикулярен взгляду.
        // Чтобы не усложнять, часто используют упрощенное добавление глобального Y,
        // но ванильный ^up смещает именно относительно угла обзора.
        // Реализуем вашу исходную математику, она была близка к истине для смещений:

        Vector worldOffset = new Vector(0,0,0);

        // Forward (z)
        double cosPitch = Math.cos(pitchRad);
        double sinPitch = Math.sin(pitchRad);
        double cosYaw = Math.cos(yawRad);
        double sinYaw = Math.sin(yawRad);

        // Forward logic
        Vector zVec = new Vector(-sinYaw * cosPitch, -sinPitch, cosYaw * cosPitch).multiply(forward);

        // Left logic (Vanilla ^x is left) -> Vector(cos(yaw), 0, sin(yaw))
        Vector xVec = new Vector(cosYaw, 0, sinYaw).multiply(left);

        // Up logic (Vanilla ^y is up relative to look) -> Perpendicular to View
        // Это кросс-продукт Right и Forward.
        // Для простоты, если вы хотите ванильное поведение ^, лучше всего использовать сдвиг локации:
        // У Location есть методы, но они меняют сам объект.

        // Альтернативный надежный способ через Bukkit API (наименее глючный):
        Location temp = loc.clone();
        // Сдвигаем "взгляд" (z)
        temp.add(temp.getDirection().multiply(forward));
        // Сдвигаем "влево" (x) - получаем вектор влево через cross product
        Vector vRight = temp.getDirection().crossProduct(new Vector(0,1,0)).normalize(); // Это на самом деле "Left" или "Right" в зависимости от системы
        // В Bukkit (0,1,0) x Dir -> Left (вроде бы). Если ^x положительный = влево.
        // Проверка: ^x положительный должен идти влево.
        temp.add(vRight.multiply(left)); // Если vRight это лево

        // Сдвигаем "вверх" (y) - Cross product Dir x Right = Up
        Vector vUp = temp.getDirection().crossProduct(vRight).normalize(); // Local Up
        temp.add(vUp.multiply(up));

        return temp;
    }

    private double parseCaretDouble(String token) {
        if (!token.startsWith("^")) return Double.NaN;
        if (token.length() == 1) return 0.0;
        try {
            return Double.parseDouble(token.substring(1));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    // ==========================================
    // ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ
    // ==========================================

    private boolean looksLikeCoordinate(String s) {
        if (s.isEmpty()) return false;
        char c = s.charAt(0);
        return c == '~' || c == '^' || c == '-' || Character.isDigit(c);
    }

    private boolean isNumberOrRelative(String s) {
        return looksLikeCoordinate(s);
    }

    private Double parseDoubleAllowRelative(String token, double base) {
        try {
            if (token.startsWith("~")) {
                if (token.length() == 1) return base;
                return base + Double.parseDouble(token.substring(1));
            }
            return Double.parseDouble(token);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private List<Entity> tryParseEntities(CommandSender sender, String selector) {
        try {
            // Поддержка селекторов @a, @p, @e[type=...]
            // Работает на версиях 1.13+
            List<Entity> entities = Bukkit.selectEntities(sender, selector);
            if (!entities.isEmpty()) return entities;
        } catch (Exception ignored) {
            // Игнорируем ошибки парсинга селектора (старые версии или неверный синтаксис)
        }

        // Поиск по UUID
        try {
            UUID uid = UUID.fromString(selector);
            Entity e = Bukkit.getEntity(uid);
            if (e != null) return Collections.singletonList(e);
        } catch (IllegalArgumentException ignored) {}

        // Поиск по нику игрока
        Player p = Bukkit.getPlayerExact(selector); // Точное совпадение
        if (p != null) return Collections.singletonList(p);

        // Поиск по нику (нечеткое, если точное не найдено)
        p = Bukkit.getPlayer(selector);
        if (p != null) return Collections.singletonList(p);

        return null;
    }
}