package com.example.gt;

/** GENERIC_BASE: calls save(..) inherited from the generic BaseRepository<Widget>. */
public class GenericBaseUser {

    private final WidgetRepository repository = new WidgetRepository();

    public void persist(Widget widget) {
        // Ground-truth target: BaseRepository#save (the generic base declaration).
        repository.save(widget);
    }
}
