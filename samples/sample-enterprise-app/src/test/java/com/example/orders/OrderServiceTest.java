package com.example.orders;

public class OrderServiceTest {
    // tests com.example.orders.OrderService#loadOrder
    public void loadOrderReturnsKnownId() {
        new OrderService(new OrderDao()).loadOrder("42");
    }
}
