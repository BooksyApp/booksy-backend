package com.booksy.platform.security;

import java.util.Map;

/**
 * What a salon role can allow. The server enforces these on every request
 * ({@link TeamPermissions}); both manager apps read this catalogue from
 * {@code GET /api/team-permissions} (the single source of truth, with AZ / EN / RU text) and
 * hide pages a role does not include. The Owner role has all of them and a few things no
 * role can be given: deleting the salon, billing, API keys, branches and paid promotion.
 */
public enum TeamPermission {
    CALENDAR_ALL("Calendar", "See everyone's calendar", "Without it, a team member sees only their own appointments.",
            "Hamının təqvimini görür", "Bu icazə olmasa, əməkdaş yalnız öz rezervlərini görür.",
            "Видит календарь всех", "Без этого сотрудник видит только свои записи."),
    BOOKINGS_CREATE("Calendar", "Create bookings", "Add new appointments to the calendar.",
            "Rezerv yaradır", "Təqvimə yeni rezerv əlavə edir.",
            "Создаёт записи", "Добавляет новые записи в календарь."),
    BOOKINGS_EDIT("Calendar", "Edit and move bookings", "Change an appointment, move it to another time, confirm or complete it.",
            "Rezervi dəyişir və köçürür", "Rezervi dəyişir, başqa vaxta keçirir, təsdiqləyir və tamamlayır.",
            "Меняет и переносит записи", "Меняет запись, переносит на другое время, подтверждает и завершает её."),
    BOOKINGS_CANCEL("Calendar", "Cancel bookings", "Cancel an appointment or mark a no-show.",
            "Rezervi ləğv edir", "Rezervi ləğv edir və ya «gəlmədi» qeyd edir.",
            "Отменяет записи", "Отменяет запись или отмечает неявку."),
    BOOKINGS_ALL("Calendar", "Work on anyone's appointments", "The actions above for other team members too, not only their own.",
            "Hamının rezervləri ilə işləyir", "Yuxarıdakı əməliyyatları yalnız özü üçün deyil, digər ustalar üçün də edir.",
            "Работает с записями всех", "Действия выше и для других мастеров, а не только для своих записей."),
    BOOKING_OVERRIDE("Calendar", "Book despite conflicts", "Save a booking even when the salon is closed, the team member is off or the time is already taken, after confirming.",
            "Toqquşmaya baxmayaraq rezerv edir", "Salon bağlı olanda, usta işləməyəndə və ya vaxt artıq tutulanda belə, təsdiqdən sonra rezervi yadda saxlayır.",
            "Записывает несмотря на конфликты", "После подтверждения сохраняет запись, даже если салон закрыт, мастер не работает или время уже занято."),
    TILL("Sales", "Take payments at the till", "Ring up visits, sell products and gift cards, use the cash drawer.",
            "Kassada ödəniş qəbul edir", "Vizitləri kassadan keçirir, məhsul və hədiyyə kartı satır, pul qutusundan istifadə edir.",
            "Принимает оплату на кассе", "Проводит визиты, продаёт товары и подарочные карты, работает с денежным ящиком."),
    SALES_DISCOUNT("Sales", "Give discounts", "Lower the price of a sale at the till.",
            "Endirim edir", "Kassada satışın qiymətini azaldır.",
            "Даёт скидки", "Снижает цену продажи на кассе."),
    SALES_VOID("Sales", "Void sales", "Cancel a sale that was rung up by mistake.",
            "Satışı ləğv edir", "Səhvən keçirilmiş satışı ləğv edir.",
            "Аннулирует продажи", "Отменяет продажу, проведённую по ошибке."),
    REFUNDS("Sales", "Refund payments", "Give money back for a completed sale.",
            "Ödənişi geri qaytarır", "Tamamlanmış satış üçün pulu geri qaytarır.",
            "Оформляет возвраты", "Возвращает деньги за завершённую продажу."),
    SALES_VIEW("Sales", "See sales history", "Past sales, receipts and invoices.",
            "Satış tarixçəsini görür", "Keçmiş satışlar, qəbzlər və hesab-fakturalar.",
            "Видит историю продаж", "Прошлые продажи, чеки и счета."),
    ANALYTICS("Finance", "See reports", "Revenue, bookings and client trends, the custom report builder.",
            "Hesabatları görür", "Gəlir, rezervlər, müştəri meylləri və fərdi hesabatlar.",
            "Видит отчёты", "Выручка, записи, динамика клиентов и конструктор отчётов."),
    MONEY("Finance", "Manage finance", "Tips, commissions, payouts, invoices, tax, expenses and cash drawer history.",
            "Maliyyəni idarə edir", "Bəxşiş, komissiya, ödənişlər, hesab-faktura, vergi, xərclər və pul qutusunun tarixçəsi.",
            "Управляет финансами", "Чаевые, комиссии, выплаты, счета, налоги, расходы и история денежного ящика."),
    PAYROLL("Finance", "Manage payroll", "Pay runs and advances.",
            "Əmək haqqını idarə edir", "Əmək haqqı hesablamaları və avanslar.",
            "Управляет зарплатой", "Расчёты зарплаты и авансы."),
    CLIENTS_VIEW("Clients", "See clients", "The client list, contact details and visit history.",
            "Müştəriləri görür", "Müştəri siyahısı, əlaqə məlumatları və vizit tarixçəsi.",
            "Видит клиентов", "Список клиентов, контакты и история визитов."),
    CLIENTS_MANAGE("Clients", "Add and edit clients", "Create clients, change their details, notes and tags.",
            "Müştəri əlavə edir və redaktə edir", "Yeni müştəri yaradır, məlumatlarını, qeydlərini və etiketlərini dəyişir.",
            "Добавляет и редактирует клиентов", "Создаёт клиентов, меняет их данные, заметки и теги."),
    CLIENTS_BLOCK("Clients", "Block clients", "Stop a client from booking online.",
            "Müştərini bloklayır", "Müştərinin onlayn rezerv etməsinin qarşısını alır.",
            "Блокирует клиентов", "Запрещает клиенту записываться онлайн."),
    CLIENTS_EXPORT("Clients", "Export the client list", "Download every client with contact details as a file.",
            "Müştəri siyahısını ixrac edir", "Bütün müştəriləri əlaqə məlumatları ilə fayl kimi yükləyir.",
            "Экспортирует список клиентов", "Скачивает всех клиентов с контактами в файл."),
    MARKETING("Marketing", "Run marketing", "Campaigns, promo codes, offers, loyalty cards, stories and referrals.",
            "Marketinqlə məşğul olur", "Kampaniyalar, promo-kodlar, təkliflər, sadiqlik kartları, hekayələr və tövsiyələr.",
            "Ведёт маркетинг", "Кампании, промокоды, предложения, карты лояльности, истории и рекомендации."),
    REVIEWS("Marketing", "Reply to reviews", "Write the salon's public replies.",
            "Rəylərə cavab verir", "Salon adından açıq cavablar yazır.",
            "Отвечает на отзывы", "Пишет публичные ответы от имени салона."),
    REVIEWS_REPORT("Marketing", "Report reviews", "Send an unfair review to booqi for checking.",
            "Rəydən şikayət edir", "Ədalətsiz rəyi yoxlanış üçün booqi-yə göndərir.",
            "Жалуется на отзывы", "Отправляет несправедливый отзыв на проверку в booqi."),
    LOOKS_PUBLISH("Marketing", "Publish looks", "Post works to the salon's looks feed and team portfolios.",
            "İşləri paylaşır", "Salonun işlər lentinə və ustaların portfoliosuna iş əlavə edir.",
            "Публикует работы", "Публикует работы в ленту салона и портфолио мастеров."),
    CATALOG("Catalogue", "Manage services and products", "Services, categories, add-ons, products, packages and memberships.",
            "Xidmət və məhsulları idarə edir", "Xidmətlər, kateqoriyalar, əlavələr, məhsullar, paketlər və abunəliklər.",
            "Управляет услугами и товарами", "Услуги, категории, допуслуги, товары, пакеты и абонементы."),
    INVENTORY("Catalogue", "Manage stock", "Stock levels, counts, transfers, suppliers and purchase orders.",
            "Anbarı idarə edir", "Qalıqlar, sayım, köçürmələr, təchizatçılar və sifarişlər.",
            "Управляет складом", "Остатки, инвентаризация, перемещения, поставщики и заказы."),
    TEAM("Team", "Manage the team", "Edit team members, their hours, rota, time off and targets.",
            "Komandanı idarə edir", "Əməkdaşları, iş saatlarını, növbələri, məzuniyyətləri və hədəfləri redaktə edir.",
            "Управляет командой", "Редактирует сотрудников, их график, смены, отпуска и цели."),
    TEAM_INVITE("Team", "Add and invite team members", "Add a new team member and send the invitation.",
            "Əməkdaş əlavə edir və dəvət göndərir", "Yeni əməkdaş əlavə edir və dəvət göndərir.",
            "Добавляет и приглашает сотрудников", "Добавляет нового сотрудника и отправляет приглашение."),
    ROLES_MANAGE("Team", "Edit roles", "Create and change roles and give team members a role. Never the Owner role.",
            "Rolları redaktə edir", "Rol yaradır, dəyişir və əməkdaşlara rol verir. Sahib rolunu heç vaxt.",
            "Редактирует роли", "Создаёт и меняет роли, назначает роли сотрудникам. Роль владельца — никогда."),
    SETTINGS("Business", "Change the salon profile", "Business profile, photos, notifications, consent forms and the activity log.",
            "Salon profilini dəyişir", "Biznes profili, şəkillər, bildirişlər, razılıq formaları və fəaliyyət jurnalı.",
            "Меняет профиль салона", "Профиль бизнеса, фото, уведомления, формы согласия и журнал действий."),
    HOURS("Business", "Change opening hours", "The salon's opening hours and days off.",
            "İş saatlarını dəyişir", "Salonun iş saatları və qeyri-iş günləri.",
            "Меняет часы работы", "Часы работы салона и выходные дни."),
    ONLINE_BOOKING("Business", "Change online booking", "Booking rules, deposits, the booking page and online sales.",
            "Onlayn rezervi idarə edir", "Rezerv qaydaları, depozitlər, rezerv səhifəsi və onlayn satış.",
            "Управляет онлайн-записью", "Правила записи, депозиты, страница записи и онлайн-продажи.");

    /** The groups in display order, with their AZ / RU names (the English name is the key). */
    public static final Map<String, String[]> GROUPS = new java.util.LinkedHashMap<>();

    static {
        GROUPS.put("Calendar", new String[] {"Təqvim", "Календарь"});
        GROUPS.put("Sales", new String[] {"Satışlar", "Продажи"});
        GROUPS.put("Finance", new String[] {"Maliyyə və hesabatlar", "Финансы и отчёты"});
        GROUPS.put("Clients", new String[] {"Müştərilər", "Клиенты"});
        GROUPS.put("Marketing", new String[] {"Marketinq və rəylər", "Маркетинг и отзывы"});
        GROUPS.put("Catalogue", new String[] {"Kataloq", "Каталог"});
        GROUPS.put("Team", new String[] {"Komanda", "Команда"});
        GROUPS.put("Business", new String[] {"Biznes", "Бизнес"});
    }

    private final String group;
    private final String label;
    private final String description;
    private final String labelAz;
    private final String descriptionAz;
    private final String labelRu;
    private final String descriptionRu;

    TeamPermission(String group, String label, String description, String labelAz, String descriptionAz,
            String labelRu, String descriptionRu) {
        this.group = group;
        this.label = label;
        this.description = description;
        this.labelAz = labelAz;
        this.descriptionAz = descriptionAz;
        this.labelRu = labelRu;
        this.descriptionRu = descriptionRu;
    }

    public String group() { return group; }
    public String label() { return label; }
    public String description() { return description; }
    public String labelAz() { return labelAz; }
    public String descriptionAz() { return descriptionAz; }
    public String labelRu() { return labelRu; }
    public String descriptionRu() { return descriptionRu; }
    public String groupAz() { return GROUPS.get(group)[0]; }
    public String groupRu() { return GROUPS.get(group)[1]; }

    public static boolean isKnown(String key) {
        for (TeamPermission p : values()) if (p.name().equals(key)) return true;
        return false;
    }
}
