package com.tomato.tomato_backend.eval.service;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.auth.repository.UserRepository;
import com.tomato.tomato_backend.common.security.JwtService;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.customer.entity.Customer;
import com.tomato.tomato_backend.customer.repository.CustomerRepository;
import com.tomato.tomato_backend.eval.dto.EvalDtos.CreateActorsRequest;
import com.tomato.tomato_backend.eval.dto.EvalDtos.CreateActorsResponse;
import com.tomato.tomato_backend.eval.dto.EvalDtos.CustomerActor;
import com.tomato.tomato_backend.eval.dto.EvalDtos.RestaurantActor;
import com.tomato.tomato_backend.eval.dto.EvalDtos.RiderActor;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.restaurant.repository.RestaurantRepository;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
public class EvalService {

    private static final int DEFAULT_RIDER_CAPACITY = 2;
    private static final int DEFAULT_AVG_PREP_MINUTES = 10;

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public EvalService(
            UserRepository userRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            JwtService jwtService,
            PasswordEncoder passwordEncoder,
            Clock clock
    ) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Transactional
    public CreateActorsResponse createActors(CreateActorsRequest request) {
        Instant now = clock.instant();
        int capacity = request.riderCapacity() != null ? request.riderCapacity() : DEFAULT_RIDER_CAPACITY;
        double baseLat = request.near().lat();
        double baseLng = request.near().lng();
        // Hash once per batch so provisioning large eval actor pools stays fast.
        String sharedHash = passwordEncoder.encode(UUID.randomUUID().toString());

        List<RiderActor> riders = new ArrayList<>(request.riders());
        for (int i = 0; i < request.riders(); i++) {
            UUID userId = UUID.randomUUID();
            String email = "rider-" + userId + "@eval.tomato.local";
            User user = userRepository.save(new User(userId, email, sharedHash, Role.RIDER, now));

            UUID riderId = UUID.randomUUID();
            Rider rider = new Rider(riderId, user, capacity, now);
            riderRepository.save(rider);

            String token = jwtService.generateToken(userId, email, Role.RIDER);
            riders.add(new RiderActor(riderId, token, capacity));
        }

        List<RestaurantActor> restaurants = new ArrayList<>(request.restaurants());
        for (int i = 0; i < request.restaurants(); i++) {
            UUID userId = UUID.randomUUID();
            String email = "restaurant-" + userId + "@eval.tomato.local";
            User user = userRepository.save(new User(userId, email, sharedHash, Role.RESTAURANT, now));

            UUID restaurantId = UUID.randomUUID();
            Restaurant restaurant = new Restaurant(
                    restaurantId,
                    user,
                    "Eval Restaurant " + (i + 1),
                    baseLat,
                    baseLng,
                    DEFAULT_AVG_PREP_MINUTES,
                    true,
                    now);
            restaurantRepository.save(restaurant);

            String token = jwtService.generateToken(userId, email, Role.RESTAURANT);
            restaurants.add(new RestaurantActor(restaurantId, token));
        }

        List<CustomerActor> customers = new ArrayList<>(request.customers());
        for (int i = 0; i < request.customers(); i++) {
            UUID userId = UUID.randomUUID();
            String email = "customer-" + userId + "@eval.tomato.local";
            User user = userRepository.save(new User(userId, email, sharedHash, Role.CUSTOMER, now));

            Customer customer = new Customer(user, "Eval Customer " + (i + 1), now);
            customerRepository.save(customer);

            String token = jwtService.generateToken(userId, email, Role.CUSTOMER);
            customers.add(new CustomerActor(userId, token));
        }

        return new CreateActorsResponse(riders, restaurants, customers);
    }
}
