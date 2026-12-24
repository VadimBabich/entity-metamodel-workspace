package io.github.vadimbabich.workspace.access;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

// Written to the database as items are added, and kept in memory for the reference.
final class AccessTree {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final short FOLDER = 0;
  private static final short FILE = 1;

  private final FixtureDatabase fixtures;
  private final long companyId;
  private final Item root;
  private final Map<Long, Item> itemsById = new HashMap<>();
  private final Map<Long, List<Policy>> policiesByItem = new HashMap<>();
  private final Set<Long> trashedIds = new HashSet<>();
  private final Set<String> inactiveOwners = new HashSet<>();
  private int namesGiven;

  private AccessTree(FixtureDatabase fixtures, long companyId, Item root) {
    this.fixtures = fixtures;
    this.companyId = companyId;
    this.root = root;
    this.itemsById.put(root.id(), root);
  }

  static AccessTree createdIn(FixtureDatabase fixtures, String alias) {
    Long companyId = fixtures.sql("insert into company (alias, name) values (:alias, :alias) returning company_id")
        .bind("alias", alias)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .block();
    Long rootId = fixtures.sql("select node_id from node where company_id = :company and parent_id is null")
        .bind("company", Objects.requireNonNull(companyId))
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .block();
    Item root = new Item(Objects.requireNonNull(rootId), null, true, null);

    return new AccessTree(fixtures, companyId, root);
  }

  long companyId() {
    return companyId;
  }

  Item root() {
    return root;
  }

  List<Item> itemsBelowRoot() {
    List<Item> belowRoot = new ArrayList<>(itemsById.values());
    belowRoot.remove(root);

    return List.copyOf(belowRoot);
  }

  @Nullable Item parentOf(Item item) {
    if (item.parentId() == null) {
      return null;
    }
    return itemsById.get(item.parentId());
  }

  List<Policy> policiesOn(Item item) {
    return policiesByItem.getOrDefault(item.id(), List.of());
  }

  Item addFolder(Item parent, String owner) {
    return add(parent, FOLDER, owner);
  }

  Item addFile(Item parent, String owner) {
    return add(parent, FILE, owner);
  }

  void addPolicy(Item scope, Map<String, String> attributes, int level) {
    fixtures.sql("""
            insert into acl.access_policy (company_id, node_id, attributes, level)
            values (:company, :node, cast(:attributes as jsonb), :level)
            """)
        .bind("company", companyId)
        .bind("node", scope.id())
        .bind("attributes", JSON.writeValueAsString(attributes))
        .bind("level", (short) level)
        .then()
        .block();

    policiesByItem.computeIfAbsent(scope.id(), _ -> new ArrayList<>()).add(new Policy(attributes, level));
  }

  void trash(Item item) {
    fixtures.sql("update node set deleted_at = now() where node_id = :node")
        .bind("node", item.id())
        .then()
        .block();

    trashedIds.add(item.id());
  }

  boolean isTrashed(Item item) {
    return trashedIds.contains(item.id());
  }

  /** Deletes the user's row first, so a tree can follow another that recorded the same user. */
  void recordUser(String sub, UserRow userRow) {
    fixtures.sql("delete from app_user where sub = :sub")
        .bind("sub", sub)
        .then()
        .block();
    fixtures.sql("delete from inactive_user where sub = :sub")
        .bind("sub", sub)
        .then()
        .block();
    inactiveOwners.remove(sub);

    if (userRow == UserRow.NONE) {
      return;
    }

    long rowsCompany = companyId;

    if (userRow == UserRow.IN_ANOTHER_COMPANY) {
      rowsCompany = anotherCompany();
    }

    fixtures.sql("insert into app_user (company_id, sub, username) values (:company, :sub, :sub)")
        .bind("company", rowsCompany)
        .bind("sub", sub)
        .then()
        .block();

    if (userRow == UserRow.MARKED_INACTIVE) {
      mark(sub);
    }

    if (userRow != UserRow.ACTIVE) {
      inactiveOwners.add(sub);
    }
  }

  private void mark(String sub) {
    fixtures.sql("insert into inactive_user (company_id, sub, marked_by) values (:company, :sub, 'administrator')")
        .bind("company", companyId)
        .bind("sub", sub)
        .then()
        .block();
  }

  boolean isInactive(@Nullable String owner) {
    return inactiveOwners.contains(owner);
  }

  private long anotherCompany() {
    Long otherCompanyId = fixtures.sql("""
            insert into company (alias, name)
            select 'beside-' || alias, 'beside-' || alias from company where company_id = :company
            on conflict (alias) do update set name = excluded.name
            returning company_id
            """)
        .bind("company", companyId)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .block();

    return Objects.requireNonNull(otherCompanyId);
  }

  private Item add(Item parent, short kindRank, String owner) {
    namesGiven++;
    Long itemId = fixtures.sql("""
            insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
            values (:company, :parent, :kind, :name, :owner, :owner)
            returning node_id
            """)
        .bind("company", companyId)
        .bind("parent", parent.id())
        .bind("kind", kindRank)
        .bind("name", "item-" + namesGiven)
        .bind("owner", owner)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .block();
    Item added = new Item(Objects.requireNonNull(itemId), parent.id(), kindRank == FOLDER, owner);

    itemsById.put(added.id(), added);
    return added;
  }

  record Item(long id, @Nullable Long parentId, boolean folder, @Nullable String owner) {
  }

  record Policy(Map<String, String> attributes, int level) {
  }

  enum UserRow {
    NONE, ACTIVE, MARKED_INACTIVE, IN_ANOTHER_COMPANY
  }
}
