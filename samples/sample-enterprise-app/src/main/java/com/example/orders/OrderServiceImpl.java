package com.example.orders;

public class OrderServiceImpl {
    private final OrderDao orderDao;

    public OrderServiceImpl(OrderDao orderDao) {
        this.orderDao = orderDao;
    }

    public String loadOrder(String id) {
        return orderDao.findOrder(id);
    }
}
