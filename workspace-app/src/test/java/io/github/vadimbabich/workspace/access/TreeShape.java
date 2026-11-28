package io.github.vadimbabich.workspace.access;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

// So that every rule meets folders at several depths, wide folders, the top level and trashed items.
enum TreeShape {

  CHAIN {
    @Override
    void grow(AccessTree company, Random random) {
      AccessTree.Item folder = company.root();

      for (int depth = 0; depth < 7; depth++) {
        folder = company.addFolder(folder, RandomPolicies.ownerFor(random));
        company.addFile(folder, RandomPolicies.ownerFor(random));
        company.addFile(folder, RandomPolicies.ownerFor(random));
      }
    }
  },

  WIDE {
    @Override
    void grow(AccessTree company, Random random) {
      for (int topLevel = 0; topLevel < 3; topLevel++) {
        AccessTree.Item folder = company.addFolder(company.root(), RandomPolicies.ownerFor(random));

        for (int child = 0; child < 12; child++) {
          if (random.nextInt(4) == 0) {
            company.addFolder(folder, RandomPolicies.ownerFor(random));
          } else {
            company.addFile(folder, RandomPolicies.ownerFor(random));
          }
        }
      }
    }
  },

  BALANCED {
    @Override
    void grow(AccessTree company, Random random) {
      growBalanced(company, company.root(), 3, random);
    }

    private void growBalanced(AccessTree company, AccessTree.Item parent, int levelsLeft, Random random) {
      for (int child = 0; child < 3; child++) {
        AccessTree.Item folder = company.addFolder(parent, RandomPolicies.ownerFor(random));

        if (levelsLeft > 1) {
          growBalanced(company, folder, levelsLeft - 1, random);
        } else {
          company.addFile(folder, RandomPolicies.ownerFor(random));
        }
      }
    }
  },

  RANDOM {
    @Override
    void grow(AccessTree company, Random random) {
      List<AccessTree.Item> folders = new ArrayList<>();
      folders.add(company.root());

      for (int added = 0; added < 40; added++) {
        AccessTree.Item parent = folders.get(random.nextInt(folders.size()));
        boolean topLevel = parent.equals(company.root());

        if (topLevel || random.nextInt(10) < 4) {
          folders.add(company.addFolder(parent, RandomPolicies.ownerFor(random)));
          continue;
        }

        AccessTree.Item file = company.addFile(parent, RandomPolicies.ownerFor(random));
        if (random.nextInt(10) == 0) {
          company.trash(file);
        }
      }

      if (folders.size() > 2) {
        company.trash(folders.get(2));
      }
    }
  };

  abstract void grow(AccessTree company, Random random);
}
