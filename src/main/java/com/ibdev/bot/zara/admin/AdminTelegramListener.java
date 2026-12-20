package com.ibdev.bot.zara.admin;

import com.ibdev.bot.zara.telegram.ChatDirectory;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.BotCommand;
import com.pengrad.telegrambot.model.CallbackQuery;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.botcommandscope.BotCommandsScopeChat;
import com.pengrad.telegrambot.model.request.InlineKeyboardButton;
import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.model.request.KeyboardButton;
import com.pengrad.telegrambot.model.request.ReplyKeyboardMarkup;
import com.pengrad.telegrambot.request.EditMessageText;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SetMyCommands;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The read-only admin console, served by the separate admin bot ({@link AdminBot}): statistics,
 * products and chats with drill-down and pagination, search, monitoring status and recent events.
 * It answers only {@code zara.admin-chat-id}; any other chat gets a one-line refusal and its button
 * taps are ignored. Registers nothing when the admin bot is disabled.
 * <p>
 * Callbacks are stateless (the page or key travels in the payload); the one piece of state is
 * "the next message is a search query", kept here because there is a single admin chat.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class AdminTelegramListener {

    private static final String REFUSAL = "Это служебный бот.";

    private static final String ADM_STATS = "ADM_STATS";
    private static final String ADM_STATUS = "ADM_STATUS";
    private static final String ADM_EVENTS = "ADM_EVENTS";
    private static final String ADM_PRODUCTS = "ADM_PRODUCTS";
    private static final String ADM_PRODUCT_PREFIX = "ADM_PRODUCT:";
    private static final String ADM_CHATS = "ADM_CHATS";
    private static final String ADM_CHAT_PREFIX = "ADM_CHAT:";
    private static final String ADM_PROD_PAGE_PREFIX = "ADM_PROD_PAGE:";
    private static final String ADM_CHAT_PAGE_PREFIX = "ADM_CHAT_PAGE:";
    private static final String ADM_NOOP = "ADM_NOOP";
    private static final int ADMIN_PAGE_SIZE = 8;
    private static final String ADM_BTN_STATS = "📊 Статистика";
    private static final String ADM_BTN_PRODUCTS = "📦 Товары";
    private static final String ADM_BTN_CHATS = "👤 Чаты";
    private static final String ADM_BTN_SEARCH = "🔎 Поиск";
    private static final String ADM_BTN_STATUS = "🩺 Статус";
    private static final String ADM_BTN_EVENTS = "🕓 События";
    private static final String ADM_BTN_HELP = "ℹ️ Помощь";
    private static final int ADMIN_SEARCH_CAP = 20;
    private static final String SEARCH_PROMPT = "🔎 Введите запрос: имя/ключ товара, @username или id чата.";

    /**
     * Telegram's command menu (the "Menu" button next to the input field). Only commands that work
     * without an argument are listed, because tapping one sends it bare; {@code /product <key>},
     * {@code /chat <id>}, {@code /fp} and {@code /fc} stay typed-only and are described in the help.
     */
    static final List<BotCommand> COMMAND_MENU = List.of(
            new BotCommand("stats", "📊 Статистика"),
            new BotCommand("products", "📦 Товары под мониторингом"),
            new BotCommand("chats", "👤 Чаты и их подписки"),
            new BotCommand("find", "🔎 Поиск товара или чата"),
            new BotCommand("status", "🩺 Статус мониторинга"),
            new BotCommand("events", "🕓 Последние события"),
            new BotCommand("help", "ℹ️ Помощь"));

    private final AdminBot adminBot;
    private final AdminCommandHandler adminCommandHandler;
    private final AdminStatusReporter adminStatusReporter;
    private final ChatDirectory chatDirectory;

    private volatile boolean awaitingSearch;

    @PostConstruct
    public void init() {
        if (this.adminBot.isEnabled()) {
            registerCommandMenu();
            this.adminBot.setUpdatesListener(this::onUpdates);
        }
    }

    /**
     * Publishes {@link #COMMAND_MENU} scoped to the admin chat, so nobody else sees the commands of a
     * service bot. Telegram keeps the menu between restarts; re-sending it on every start keeps it in
     * step with the code. A failure only costs the menu, never the console, so it is logged and skipped.
     */
    private void registerCommandMenu() {
        try {
            final var response = this.adminBot.execute(
                    new SetMyCommands(COMMAND_MENU.toArray(BotCommand[]::new))
                            .scope(new BotCommandsScopeChat(this.adminBot.adminChatId())));
            if (response != null && !response.isOk()) {
                log.warn("Admin bot command menu rejected by Telegram: {} {}", response.errorCode(), response.description());
            }
        } catch (final Exception e) {
            log.warn("Admin bot command menu not registered: {}", e.getMessage());
        }
    }

    private int onUpdates(final List<Update> updates) {
        for (final var u : updates) {
            try {
                if (u.callbackQuery() != null) {
                    handleCallback(u.callbackQuery());
                } else if (u.message() != null && u.message().text() != null) {
                    handleMessage(u.message().chat().id(), u.message().text().trim());
                }
            } catch (final Exception e) {
                log.error("Admin bot failed to handle an update: {}", e.getMessage(), e);
            }
        }
        return UpdatesListener.CONFIRMED_UPDATES_ALL;
    }

    private void handleMessage(final long chatId, final String text) {
        if (!this.adminBot.isAdmin(chatId)) {
            this.adminBot.execute(new SendMessage(chatId, REFUSAL));
            return;
        }
        handleAdminMessage(chatId, text);
    }

    private void handleCallback(final CallbackQuery cq) {
        final var chatId = cq.message().chat().id();
        final var data = cq.data();
        if (data == null || !this.adminBot.isAdmin(chatId)) {
            return;
        }
        handleAdminCallback(chatId, cq.message().messageId(), data);
    }

    /**
     * The admin bot's bottom menu, attached to every message the console sends.
     */
    private ReplyKeyboardMarkup adminMenuKeyboard() {
        return new ReplyKeyboardMarkup(
                new KeyboardButton[]{new KeyboardButton(ADM_BTN_STATS), new KeyboardButton(ADM_BTN_PRODUCTS)},
                new KeyboardButton[]{new KeyboardButton(ADM_BTN_CHATS), new KeyboardButton(ADM_BTN_SEARCH)},
                new KeyboardButton[]{new KeyboardButton(ADM_BTN_STATUS), new KeyboardButton(ADM_BTN_EVENTS)},
                new KeyboardButton[]{new KeyboardButton(ADM_BTN_HELP)}
        )
                .resizeKeyboard(true)
                .oneTimeKeyboard(false)
                .selective(true);
    }

    /**
     * Bottom-menu buttons and the /stats-family commands map to the read-only admin views; anything
     * else (including product links) falls back to the admin help — the admin bot never scrapes a
     * product or subscribes.
     */
    private void handleAdminMessage(final long chatId, final String text) {
        final var t = text.trim();

        if (t.equals(ADM_BTN_STATS)) {
            send(chatId, this.adminCommandHandler.overview(), adminStatsKeyboard());
            return;
        }
        if (t.equals(ADM_BTN_PRODUCTS)) {
            openAdminProducts(chatId);
            return;
        }
        if (t.equals(ADM_BTN_CHATS)) {
            openAdminChats(chatId);
            return;
        }
        if (t.equals(ADM_BTN_STATUS) || t.equalsIgnoreCase("/status")) {
            send(chatId, this.adminStatusReporter.render(), adminStatusKeyboard());
            return;
        }
        if (t.equals(ADM_BTN_EVENTS) || t.equalsIgnoreCase("/events")) {
            send(chatId, this.adminStatusReporter.renderRecent(), adminEventsKeyboard());
            return;
        }
        if (t.equals(ADM_BTN_SEARCH) || t.equalsIgnoreCase("/find")) {
            this.awaitingSearch = true;
            send(chatId, SEARCH_PROMPT);
            return;
        }
        if (t.equals(ADM_BTN_HELP)) {
            send(chatId, this.adminCommandHandler.help());
            return;
        }

        final var lower = t.toLowerCase();
        if (lower.startsWith("/find ")) {
            performAdminSearch(chatId, t.substring("/find ".length()), true, true);
            return;
        }
        if (lower.startsWith("/fp ")) {
            performAdminSearch(chatId, t.substring("/fp ".length()), true, false);
            return;
        }
        if (lower.startsWith("/fc ")) {
            performAdminSearch(chatId, t.substring("/fc ".length()), false, true);
            return;
        }

        if (this.awaitingSearch) {
            this.awaitingSearch = false;
            performAdminSearch(chatId, t, true, true);
            return;
        }

        final var reply = this.adminCommandHandler.tryHandle(chatId, t);
        if (reply.isPresent()) {
            send(chatId, reply.get());
            return;
        }

        send(chatId, "🛠 Админ-панель. Выбирай в меню ниже или командами.\n\n" + this.adminCommandHandler.help());
    }

    /**
     * Runs an admin search over products (key/name) and/or chats (id/@username) and returns the matches
     * as tappable buttons (the same drill-down targets as the lists), capped so the result stays readable.
     */
    private void performAdminSearch(final long chatId, final String rawQuery, final boolean products, final boolean chats) {
        final var query = rawQuery.trim();
        final var productKeys = products ? this.adminCommandHandler.searchProductKeys(query) : List.<String>of();
        final var chatIds = chats ? this.adminCommandHandler.searchChatIds(query) : List.<Long>of();

        if (productKeys.isEmpty() && chatIds.isEmpty()) {
            send(chatId, "🔎 По «" + query + "» ничего не найдено.");
            return;
        }

        final var kb = new InlineKeyboardMarkup();
        var shown = 0;
        for (final var key : productKeys) {
            if (shown++ >= ADMIN_SEARCH_CAP) {
                break;
            }
            kb.addRow(adminProductButton(key));
        }
        for (final var id : chatIds) {
            if (shown++ >= ADMIN_SEARCH_CAP) {
                break;
            }
            kb.addRow(adminChatButton(id));
        }

        final var total = productKeys.size() + chatIds.size();
        final var note = total > ADMIN_SEARCH_CAP ? " (показаны первые " + ADMIN_SEARCH_CAP + ", уточните запрос)" : "";
        send(chatId, "🔎 Результаты по «" + query + "»" + note + ":", kb);
    }

    private void openAdminProducts(final long chatId) {
        if (this.adminCommandHandler.menuProductKeys().isEmpty()) {
            send(chatId, "Нет активных товаров.");
            return;
        }
        send(chatId, "📦 Выбери товар:", adminProductsKeyboard(0));
    }

    private void openAdminChats(final long chatId) {
        if (this.adminCommandHandler.menuChatIds().isEmpty()) {
            send(chatId, "Нет активных чатов.");
            return;
        }
        send(chatId, "👤 Выбери чат:", adminChatsKeyboard(0));
    }

    private void handleAdminCallback(final long chatId, final int messageId, final String data) {
        if (data.equals(ADM_NOOP)) {
            return;
        }
        if (data.equals(ADM_STATS)) {
            editText(chatId, messageId, this.adminCommandHandler.overview(), adminStatsKeyboard());
            return;
        }
        if (data.equals(ADM_STATUS)) {
            editText(chatId, messageId, this.adminStatusReporter.render(), adminStatusKeyboard());
            return;
        }
        if (data.equals(ADM_EVENTS)) {
            editText(chatId, messageId, this.adminStatusReporter.renderRecent(), adminEventsKeyboard());
            return;
        }
        if (data.equals(ADM_PRODUCTS)) {
            showAdminProducts(chatId, messageId, 0);
            return;
        }
        if (data.startsWith(ADM_PROD_PAGE_PREFIX)) {
            showAdminProducts(chatId, messageId, parsePage(data, ADM_PROD_PAGE_PREFIX));
            return;
        }
        if (data.startsWith(ADM_PRODUCT_PREFIX)) {
            final var key = data.substring(ADM_PRODUCT_PREFIX.length());
            editText(chatId, messageId, this.adminCommandHandler.productDetails(key), adminProductBackKeyboard(key));
            return;
        }
        if (data.equals(ADM_CHATS)) {
            showAdminChats(chatId, messageId, 0);
            return;
        }
        if (data.startsWith(ADM_CHAT_PAGE_PREFIX)) {
            showAdminChats(chatId, messageId, parsePage(data, ADM_CHAT_PAGE_PREFIX));
            return;
        }
        if (data.startsWith(ADM_CHAT_PREFIX)) {
            final var id = data.substring(ADM_CHAT_PREFIX.length());
            editText(chatId, messageId, this.adminCommandHandler.chatDetails(id), adminChatBackKeyboard(id));
        }
    }

    private void showAdminProducts(final long chatId, final int messageId, final int page) {
        if (this.adminCommandHandler.menuProductKeys().isEmpty()) {
            editText(chatId, messageId, "Нет активных товаров.", null);
        } else {
            editText(chatId, messageId, "📦 Выбери товар:", adminProductsKeyboard(page));
        }
    }

    private void showAdminChats(final long chatId, final int messageId, final int page) {
        if (this.adminCommandHandler.menuChatIds().isEmpty()) {
            editText(chatId, messageId, "Нет активных чатов.", null);
        } else {
            editText(chatId, messageId, "👤 Выбери чат:", adminChatsKeyboard(page));
        }
    }

    private int parsePage(final String data, final String prefix) {
        try {
            return Math.max(0, Integer.parseInt(data.substring(prefix.length())));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private InlineKeyboardMarkup adminProductsKeyboard(final int page) {
        final var buttons = new ArrayList<InlineKeyboardButton>();
        for (final var key : this.adminCommandHandler.menuProductKeys()) {
            buttons.add(adminProductButton(key));
        }
        return paginatedKeyboard(buttons, page, ADM_PROD_PAGE_PREFIX);
    }

    private InlineKeyboardButton adminProductButton(final String key) {
        return new InlineKeyboardButton(
                "👕 " + adminButtonLabel(this.adminCommandHandler.nameOf(key)) + " [" + key + "]")
                .callbackData(ADM_PRODUCT_PREFIX + key);
    }

    private InlineKeyboardButton adminChatButton(final long id) {
        return new InlineKeyboardButton("👤 " + adminButtonLabel(this.chatDirectory.label(id)))
                .callbackData(ADM_CHAT_PREFIX + id);
    }

    private InlineKeyboardMarkup adminProductBackKeyboard(final String key) {
        return new InlineKeyboardMarkup(
                new InlineKeyboardButton("◀️ К товарам").callbackData(ADM_PRODUCTS),
                new InlineKeyboardButton("🔄 Обновить").callbackData(ADM_PRODUCT_PREFIX + key));
    }

    private InlineKeyboardMarkup adminStatsKeyboard() {
        return new InlineKeyboardMarkup(new InlineKeyboardButton("🔄 Обновить").callbackData(ADM_STATS));
    }

    private InlineKeyboardMarkup adminStatusKeyboard() {
        return new InlineKeyboardMarkup(new InlineKeyboardButton("🔄 Обновить").callbackData(ADM_STATUS));
    }

    private InlineKeyboardMarkup adminEventsKeyboard() {
        return new InlineKeyboardMarkup(new InlineKeyboardButton("🔄 Обновить").callbackData(ADM_EVENTS));
    }

    private InlineKeyboardMarkup adminChatsKeyboard(final int page) {
        final var buttons = new ArrayList<InlineKeyboardButton>();
        for (final var id : this.adminCommandHandler.menuChatIds()) {
            buttons.add(adminChatButton(id));
        }
        return paginatedKeyboard(buttons, page, ADM_CHAT_PAGE_PREFIX);
    }

    /**
     * Splits a long list of item buttons into pages of {@link #ADMIN_PAGE_SIZE}, appending a
     * ◀️ / n·N / ▶️ navigation row (with the stateless page carried in the callback) only when there
     * is more than one page. The page indicator is a no-op button ({@link #ADM_NOOP}).
     */
    private InlineKeyboardMarkup paginatedKeyboard(
            final List<InlineKeyboardButton> items, final int page, final String pagePrefix) {
        final var pages = Math.max(1, (items.size() + ADMIN_PAGE_SIZE - 1) / ADMIN_PAGE_SIZE);
        final var current = Math.max(0, Math.min(page, pages - 1));
        final var from = current * ADMIN_PAGE_SIZE;
        final var to = Math.min(from + ADMIN_PAGE_SIZE, items.size());

        final var kb = new InlineKeyboardMarkup();
        for (int i = from; i < to; i++) {
            kb.addRow(items.get(i));
        }
        if (pages > 1) {
            final var nav = new ArrayList<InlineKeyboardButton>();
            if (current > 0) {
                nav.add(new InlineKeyboardButton("◀️").callbackData(pagePrefix + (current - 1)));
            }
            nav.add(new InlineKeyboardButton((current + 1) + "/" + pages).callbackData(ADM_NOOP));
            if (current < pages - 1) {
                nav.add(new InlineKeyboardButton("▶️").callbackData(pagePrefix + (current + 1)));
            }
            kb.addRow(nav.toArray(new InlineKeyboardButton[0]));
        }
        kb.addRow(new InlineKeyboardButton("🔄 Обновить").callbackData(pagePrefix + current));
        return kb;
    }

    private InlineKeyboardMarkup adminChatBackKeyboard(final String id) {
        return new InlineKeyboardMarkup(
                new InlineKeyboardButton("◀️ К чатам").callbackData(ADM_CHATS),
                new InlineKeyboardButton("🔄 Обновить").callbackData(ADM_CHAT_PREFIX + id));
    }

    private String adminButtonLabel(final String name) {
        if (name == null) {
            return "?";
        }
        return name.length() > 24 ? name.substring(0, 24) + "…" : name;
    }

    private void send(final long chatId, final String text) {
        send(chatId, text, null);
    }

    private void send(final long chatId, final String text, final InlineKeyboardMarkup kb) {
        final var msg = new SendMessage(chatId, text);
        msg.replyMarkup(kb != null ? kb : adminMenuKeyboard());
        this.adminBot.execute(msg);
    }

    private void editText(final long chatId, final int messageId, final String text, final InlineKeyboardMarkup kb) {
        final var edit = new EditMessageText(chatId, messageId, text);
        if (kb != null) {
            edit.replyMarkup(kb);
        }
        this.adminBot.execute(edit);
    }
}
