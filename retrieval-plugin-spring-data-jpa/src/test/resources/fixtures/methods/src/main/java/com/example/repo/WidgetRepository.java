package com.example.repo;
import com.example.model.Widget;
import org.springframework.data.jpa.repository.JpaRepository;
public interface WidgetRepository extends JpaRepository<Widget, Long> {
    Widget findByName(String name);
    default Widget firstOrNull() { return null; }
    static Widget empty() { return null; }
}
