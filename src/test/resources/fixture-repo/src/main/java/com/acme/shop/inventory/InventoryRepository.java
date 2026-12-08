package com.acme.shop.inventory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory stock levels per SKU. {@link #reserve} is atomic per SKU so two concurrent checkouts
 * can never oversell the last unit.
 */
public class InventoryRepository {

    private final Map<String, Integer> stock = new ConcurrentHashMap<>();

    public void restock(String sku, int quantity) {
        stock.merge(sku, quantity, Integer::sum);
    }

    /** Decrements stock if enough units are available; returns false (and changes nothing) otherwise. */
    public boolean reserve(String sku, int quantity) {
        boolean[] reserved = {false};
        stock.computeIfPresent(sku, (k, available) -> {
            if (available >= quantity) {
                reserved[0] = true;
                return available - quantity;
            }
            return available;
        });
        return reserved[0];
    }

    public void release(String sku, int quantity) {
        stock.merge(sku, quantity, Integer::sum);
    }

    public int available(String sku) {
        return stock.getOrDefault(sku, 0);
    }
}
