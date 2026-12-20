package com.ibdev.bot.zara.admin;

import com.google.gson.Gson;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.service.subscription.SubscriptionService;
import com.ibdev.bot.zara.telegram.ChatDirectory;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.BotCommand;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.botcommandscope.BotCommandsScopeChat;
import com.pengrad.telegrambot.model.request.InlineKeyboardButton;
import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.model.request.ReplyKeyboardMarkup;
import com.pengrad.telegrambot.request.BaseRequest;
import com.pengrad.telegrambot.request.SetMyCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.*;

import static com.ibdev.bot.zara.storage.model.SubscriptionMode.AWAIT_RESTOCK;
import static com.ibdev.bot.zara.storage.model.SubscriptionMode.WATCH_IN_STOCK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The admin console on the separate admin bot: menus, drill-downs, pagination, search, status and
 * events for the configured admin chat; a refusal for anyone else; nothing at all when the admin bot
 * is disabled.
 *
 * @author i.bogatskii
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminTelegramListenerTest {

    private static final long CHAT = 555L;
    private static final long STRANGER = 999L;

    @Mock
    private TelegramBot adminTelegram;

    @Mock
    private SubscriptionService subscriptionService;

    @Mock
    private AdminStatusReporter adminStatusReporter;

    private final ChatDirectory chatDirectory = new ChatDirectory();
    private final Gson gson = new Gson();

    private AdminTelegramListener newListener(final AdminBot adminBot) {
        final var props = new ZaraProperties();
        props.setAdminChatId(CHAT);
        return new AdminTelegramListener(adminBot,
                new AdminCommandHandler(subscriptionService, props, chatDirectory), adminStatusReporter, chatDirectory);
    }

    private UpdatesListener adminListener() {
        newListener(new AdminBot(adminTelegram, CHAT)).init();
        final var captor = ArgumentCaptor.forClass(UpdatesListener.class);
        verify(adminTelegram).setUpdatesListener(captor.capture());
        return captor.getValue();
    }

    private void processText(final UpdatesListener l, final String text) {
        processTextFrom(l, CHAT, text);
    }

    private void processTextFrom(final UpdatesListener l, final long chat, final String text) {
        l.process(List.of(gson.fromJson(
                "{\"message\":{\"message_id\":10,\"chat\":{\"id\":" + chat + "},\"text\":\"" + text + "\"}}",
                Update.class)));
    }

    private void processCallback(final UpdatesListener l, final String data) {
        processCallbackFrom(l, CHAT, data);
    }

    private void processCallbackFrom(final UpdatesListener l, final long chat, final String data) {
        l.process(List.of(gson.fromJson(
                "{\"callback_query\":{\"id\":\"cb\",\"data\":\"" + data + "\"," +
                        "\"message\":{\"message_id\":10,\"chat\":{\"id\":" + chat + "}}}}",
                Update.class)));
    }

    /**
     * The console's replies, without the command menu registered once at startup.
     */
    private List<BaseRequest> requests(final int atLeast) {
        return allRequests(atLeast).stream()
                .filter(r -> !(r instanceof SetMyCommands))
                .toList();
    }

    private List<BaseRequest> allRequests(final int atLeast) {
        final var captor = ArgumentCaptor.forClass(BaseRequest.class);
        verify(adminTelegram, atLeast(atLeast)).execute(captor.capture());
        return captor.getAllValues();
    }

    private SetMyCommands registeredMenu() {
        return allRequests(1).stream()
                .filter(SetMyCommands.class::isInstance)
                .map(SetMyCommands.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no SetMyCommands was sent"));
    }

    private List<String> menuCommands() {
        return Arrays.stream((BotCommand[]) registeredMenu().getParameters().get("commands"))
                .map(BotCommand::command)
                .toList();
    }

    private InlineKeyboardMarkup markupOf(final BaseRequest<?, ?> request) {
        return (InlineKeyboardMarkup) request.getParameters().get("reply_markup");
    }

    private List<String> callbackDatas(final InlineKeyboardMarkup markup) {
        return Arrays.stream(markup.inlineKeyboard())
                .flatMap(Arrays::stream)
                .map(InlineKeyboardButton::callbackData)
                .filter(Objects::nonNull)
                .toList();
    }

    private String textOf(final BaseRequest<?, ?> request) {
        return (String) request.getParameters().get("text");
    }

    private void stubAdminData() {
        when(subscriptionService.activeProductKeys()).thenReturn(new LinkedHashSet<>(List.of("K1", "K2")));
        when(subscriptionService.getActiveWatches("K1"))
                .thenReturn(List.of(new SubscriptionService.Watch(1L, "S", AWAIT_RESTOCK),
                        new SubscriptionService.Watch(2L, "M", WATCH_IN_STOCK)));
        when(subscriptionService.getActiveWatches("K2"))
                .thenReturn(List.of(new SubscriptionService.Watch(1L, "L", AWAIT_RESTOCK)));
        when(subscriptionService.getSubscribersByProduct("K1")).thenReturn(Map.of(1L, Set.of("S"), 2L, Set.of("M")));
        when(subscriptionService.getSubscribersByProduct("K2")).thenReturn(Map.of(1L, Set.of("L")));
        when(subscriptionService.findProductRef("K1"))
                .thenReturn(new SubscriptionService.ProductRef("https://z/k1", "Куртка"));
        when(subscriptionService.findProductRef("K2"))
                .thenReturn(new SubscriptionService.ProductRef("https://z/k2", "Джинсы"));
        when(subscriptionService.loadLastKnownPrices()).thenReturn(Map.of());
    }

    @Test
    void adminProductsButtonShowsPerProductButtons() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "📦 Товары");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_PRODUCT:K1", "ADM_PRODUCT:K2");
    }

    @Test
    void adminProductCallbackShowsDetailsWithBackButton() {
        stubAdminData();
        final var admin = adminListener();

        processCallback(admin, "ADM_PRODUCT:K1");

        final var msg = requests(1).getLast();
        assertThat(textOf(msg)).contains("Куртка", "чат 1");
        assertThat(callbackDatas(markupOf(msg))).contains("ADM_PRODUCTS");
    }

    @Test
    void adminChatsButtonShowsPerChatButtons() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "👤 Чаты");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_CHAT:1", "ADM_CHAT:2");
    }

    @Test
    void adminStatsButtonShowsOverview() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "📊 Статистика");

        assertThat(textOf(requests(1).getLast())).contains("Товаров в мониторинге", "Уникальных чатов");
    }

    @Test
    void productLinkInAdminBotShowsAdminHelp() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "https://www.zara.com/x-p12345.html");

        assertThat(textOf(requests(1).getLast())).contains("Админ-панель");
    }

    @Test
    void adminProductsFirstPageShowsEightItemsAndNextNav() {
        final var keys = new LinkedHashSet<String>();
        for (int i = 0; i < 20; i++) {
            keys.add(String.format("K%02d", i));
        }
        when(subscriptionService.activeProductKeys()).thenReturn(keys);
        final var admin = adminListener();

        processText(admin, "📦 Товары");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_PRODUCT:K00", "ADM_PRODUCT:K07", "ADM_PROD_PAGE:1");
        assertThat(data).doesNotContain("ADM_PRODUCT:K08");
    }

    @Test
    void adminProductsSecondPageShowsPrevAndNextNav() {
        final var keys = new LinkedHashSet<String>();
        for (int i = 0; i < 20; i++) {
            keys.add(String.format("K%02d", i));
        }
        when(subscriptionService.activeProductKeys()).thenReturn(keys);
        final var admin = adminListener();

        processCallback(admin, "ADM_PROD_PAGE:1");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_PRODUCT:K08", "ADM_PRODUCT:K15", "ADM_PROD_PAGE:0", "ADM_PROD_PAGE:2");
        assertThat(data).doesNotContain("ADM_PRODUCT:K07", "ADM_PRODUCT:K16");
    }

    @Test
    void adminProductsSinglePageHasNoNav() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "📦 Товары");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_PRODUCT:K1", "ADM_PRODUCT:K2");
        assertThat(data).doesNotContain("ADM_PROD_PAGE:1", "ADM_NOOP");
    }

    @Test
    void adminChatsPaginate() {
        final var subs = new java.util.HashMap<Long, Set<String>>();
        for (long i = 1; i <= 20; i++) {
            subs.put(i, Set.of("S"));
        }
        when(subscriptionService.activeProductKeys()).thenReturn(new LinkedHashSet<>(List.of("K1")));
        when(subscriptionService.getSubscribersByProduct("K1")).thenReturn(subs);
        final var admin = adminListener();

        processText(admin, "👤 Чаты");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_CHAT:1", "ADM_CHAT:8", "ADM_CHAT_PAGE:1");
        assertThat(data).doesNotContain("ADM_CHAT:9");
    }

    @Test
    void adminProductDetailsHasRefreshAndBack() {
        stubAdminData();
        final var admin = adminListener();

        processCallback(admin, "ADM_PRODUCT:K1");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_PRODUCTS", "ADM_PRODUCT:K1");
    }

    @Test
    void adminChatDetailsHasRefreshAndBack() {
        stubAdminData();
        final var admin = adminListener();

        processCallback(admin, "ADM_CHAT:1");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_CHATS", "ADM_CHAT:1");
    }

    @Test
    void adminProductsListHasRefresh() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "📦 Товары");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_PROD_PAGE:0");
    }

    @Test
    void adminStatsShowsRefreshButton() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "📊 Статистика");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_STATS");
    }

    @Test
    void adminStatsRefreshReRendersOverview() {
        stubAdminData();
        final var admin = adminListener();

        processCallback(admin, "ADM_STATS");

        assertThat(textOf(requests(1).getLast())).contains("Товаров в мониторинге");
    }

    @Test
    void adminFindUnifiedReturnsProductsAndChats() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "/find 1");

        assertThat(callbackDatas(markupOf(requests(1).getLast()))).contains("ADM_PRODUCT:K1", "ADM_CHAT:1");
    }

    @Test
    void adminFindProductScopeReturnsOnlyProducts() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "/fp 1");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_PRODUCT:K1");
        assertThat(data).noneMatch(d -> d.startsWith("ADM_CHAT:"));
    }

    @Test
    void adminFindChatScopeReturnsOnlyChats() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "/fc 1");

        final var data = callbackDatas(markupOf(requests(1).getLast()));
        assertThat(data).contains("ADM_CHAT:1");
        assertThat(data).noneMatch(d -> d.startsWith("ADM_PRODUCT:"));
    }

    @Test
    void adminSearchButtonPromptsThenNextMessageSearches() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "🔎 Поиск");
        processText(admin, "курт");

        assertThat(callbackDatas(markupOf(requests(2).getLast()))).contains("ADM_PRODUCT:K1");
    }

    @Test
    void adminFindNoMatchReports() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "/find zzz");

        assertThat(textOf(requests(1).getLast())).contains("не найдено");
    }

    @Test
    void adminStatusButtonShowsStatusWithRefresh() {
        when(adminStatusReporter.render()).thenReturn("🩺 Статус мониторинга\nТик #1");
        final var admin = adminListener();

        processText(admin, "🩺 Статус");

        final var msg = requests(1).getLast();
        assertThat(textOf(msg)).contains("Статус мониторинга");
        assertThat(callbackDatas(markupOf(msg))).contains("ADM_STATUS");
    }

    @Test
    void adminStatusRefreshCallbackReRenders() {
        when(adminStatusReporter.render()).thenReturn("🩺 Статус мониторинга\nТик #2");
        final var admin = adminListener();

        processCallback(admin, "ADM_STATUS");

        assertThat(textOf(requests(1).getLast())).contains("Статус мониторинга");
    }

    @Test
    void adminEventsButtonShowsRecentWithRefresh() {
        when(adminStatusReporter.renderRecent()).thenReturn("🕓 Последние события:\n2м назад · ✅ Куртка");
        final var admin = adminListener();

        processText(admin, "🕓 События");

        final var msg = requests(1).getLast();
        assertThat(textOf(msg)).contains("Последние события");
        assertThat(callbackDatas(markupOf(msg))).contains("ADM_EVENTS");
    }

    @Test
    void adminEventsRefreshCallbackReRenders() {
        when(adminStatusReporter.renderRecent()).thenReturn("🕓 Последние события:\n…");
        final var admin = adminListener();

        processCallback(admin, "ADM_EVENTS");

        assertThat(textOf(requests(1).getLast())).contains("Последние события");
    }

    @Test
    void strangerGetsRefusalAndNoData() {
        final var admin = adminListener();

        processTextFrom(admin, STRANGER, "📊 Статистика");

        final var sent = requests(1);
        assertThat(sent).hasSize(1);
        assertThat(textOf(sent.getFirst())).isEqualTo("Это служебный бот.");
        assertThat(sent.getFirst().getParameters()).containsEntry("chat_id", STRANGER);
        verifyNoInteractions(subscriptionService);
    }

    @Test
    void strangerCallbackIgnored() {
        final var admin = adminListener();

        processCallbackFrom(admin, STRANGER, "ADM_PRODUCTS");

        verify(adminTelegram, never()).execute(argThat(r -> !SetMyCommands.class.isInstance(r)));
        verifyNoInteractions(subscriptionService);
    }

    @Test
    void disabledAdminBotRegistersNoListener() {
        newListener(new AdminBot(adminTelegram, 0L)).init();

        verify(adminTelegram, never()).setUpdatesListener(any());
    }

    @Test
    void registersTheCommandMenuForTheAdminChatOnly() {
        adminListener();

        final var menu = registeredMenu();
        assertThat(menuCommands()).containsExactly("stats", "products", "chats", "find", "status", "events", "help");
        final var scope = (BotCommandsScopeChat) menu.getParameters().get("scope");
        assertThat(scope.getChatId()).isEqualTo(CHAT);
    }

    @Test
    void everyMenuCommandHasItsOwnView() {
        stubAdminData();
        when(adminStatusReporter.render()).thenReturn("🩺 Статус мониторинга");
        when(adminStatusReporter.renderRecent()).thenReturn("🕓 Последние события:");
        final var admin = adminListener();

        for (final var command : menuCommands()) {
            processText(admin, "/" + command);
            assertThat(textOf(requests(1).getLast()))
                    .as("/" + command)
                    .doesNotStartWith("🛠 Админ-панель");
        }
    }

    @Test
    void bareFindPromptsThenNextMessageSearches() {
        stubAdminData();
        final var admin = adminListener();

        processText(admin, "/find");
        assertThat(textOf(requests(1).getLast())).contains("Введите запрос");

        processText(admin, "курт");
        assertThat(callbackDatas(markupOf(requests(2).getLast()))).contains("ADM_PRODUCT:K1");
    }

    @Test
    void consoleStillStartsWhenTheCommandMenuIsRejected() {
        when(adminTelegram.execute(any(SetMyCommands.class))).thenThrow(new IllegalStateException("network down"));

        adminListener();

        verify(adminTelegram).setUpdatesListener(any());
    }

    @Test
    void disabledAdminBotRegistersNoCommandMenu() {
        newListener(new AdminBot(adminTelegram, 0L)).init();

        verify(adminTelegram, never()).execute(any());
    }

    @Test
    void adminMenuIsTheBottomKeyboard() {
        final var admin = adminListener();

        processText(admin, "/start");

        final var markup = requests(1).getLast().getParameters().get("reply_markup");
        assertThat(markup).isInstanceOf(ReplyKeyboardMarkup.class);
        assertThat(gson.toJson(markup)).contains("📊 Статистика");
    }
}
