# VillagerMarket
*The shop plugin you've been looking for! Perfect for semi-vanilla servers.*

VillagerMarket is the all-in-one shop plugin. With VillagerMarket you can let player setup 
their own shops in a predefined shopping district, or let them place their own shops using 
shop items. **Sell**, **buy** and **trade** items, in both permanent and **rentable shops**.

## Developer API

```xml
<repository>
  <id>jitpack.io</id>
  <url>https://jitpack.io</url>
</repository>
```
```xml
<dependency>
  <groupId>com.github.Bestem0r</groupId>
  <artifactId>VillagerMarket</artifactId>
   <version>1.10.5</version>
</dependency>
```

## Support
- [Discord](https://discord.com/invite/a5fNDQY)
- [Wiki](https://vebjorn-elvekrok.gitbook.io/villager-market/)

## RepubliCraft fork: nearby restock

This fork lets **player shops refill their storage from containers placed around the shop villager**
(for example a chest or barrel fed by a Create factory).

- When a customer opens the shop, and right before each purchase, the shop tops up every item it
  sells (mode *sell* or *buy and sell*) up to `target_stock`, taking items from the allowed
  containers within `radius` blocks of the villager.
- Only items that match exactly (same type and same meta) are taken.
- Items that do not fit in the shop storage are put back (or dropped next to the villager).
- Admin shops are not affected (their stock is already infinite).
- **Chest visits:** from time to time the shop villager walks to one of its stock containers,
  opens it, restocks, and walks back to its spot (only villagers without AI, only on the same
  floor with a free straight path, and only when a player is within 32 blocks to see it).

```yaml
nearby_restock:
  enabled: true
  radius: 3          # max 8
  target_stock: 64
  containers:
    - CHEST
    - TRAPPED_CHEST
    - BARREL
  chest_visits:
    enabled: true
    average_interval: 90   # seconds
    speed: 0.1             # blocks per tick
    pause: 40              # ticks at the container
```

**FR :** le PNJ vendeur d'une boutique de joueur se réapprovisionne tout seul dans les coffres,
coffres piégés et tonneaux posés à moins de `radius` blocs de lui, quand un client ouvre la
boutique et juste avant chaque achat. Il garde jusqu'à `target_stock` exemplaires de chaque
item vendu. De temps en temps, le PNJ marche jusqu'à un de ses coffres, l'ouvre, range, puis
revient à sa place. Le jar compilé se télécharge dans l'onglet **Actions** du dépôt (artefact
`VillagerMarket-RepubliCraft`).
